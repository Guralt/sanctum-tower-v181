package com.sanctum.tower.shield

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

object DnsPacketCodec {

    data class DnsQuestion(
        val transactionId: Int,
        val flags: Int,
        val domain: String,
        val qType: Int,
        val qClass: Int,
        val questionEndOffset: Int
    )

    data class ParsedIpv4UdpPacket(
        val srcIp: ByteArray,
        val dstIp: ByteArray,
        val srcPort: Int,
        val dstPort: Int,
        val ihl: Int,
        val totalLen: Int,
        val payloadOffset: Int,
        val payloadLen: Int
    )

    data class ParsedIpv6UdpPacket(
        val srcIp: ByteArray,
        val dstIp: ByteArray,
        val srcPort: Int,
        val dstPort: Int,
        val payloadOffset: Int,
        val payloadLen: Int
    )

    fun parseDnsQuery(payload: ByteArray, length: Int = payload.size): DnsQuestion? =
        parseDnsQuery(payload, 0, length)

    fun parseDnsQuery(payload: ByteArray, offset: Int, length: Int): DnsQuestion? {
        if (offset < 0 || length < 12 || offset + length > payload.size) return null
        val end = offset + length
        val txId = ((payload[offset].toInt() and 0xFF) shl 8) or (payload[offset + 1].toInt() and 0xFF)
        val flags = ((payload[offset + 2].toInt() and 0xFF) shl 8) or (payload[offset + 3].toInt() and 0xFF)
        // Must be a query (QR bit == 0)
        if ((flags and 0x8000) != 0) return null
        val qdCount = ((payload[offset + 4].toInt() and 0xFF) shl 8) or (payload[offset + 5].toInt() and 0xFF)
        if (qdCount < 1) return null

        val sb = StringBuilder(64)
        var pos = offset + 12
        var labelSteps = 0
        while (pos < end) {
            val len = payload[pos].toInt() and 0xFF
            if (len == 0) {
                pos++
                break
            }
            // Reject pointers in QNAME of initial queries or invalid label lengths
            if ((len and 0xC0) != 0 || pos + 1 + len > end || labelSteps++ > 64) {
                return null
            }
            if (sb.isNotEmpty()) sb.append('.')
            for (i in 0 until len) {
                sb.append((payload[pos + 1 + i].toInt() and 0xFF).toChar())
            }
            pos += 1 + len
        }

        if (pos + 4 > end) return null
        val qType = ((payload[pos].toInt() and 0xFF) shl 8) or (payload[pos + 1].toInt() and 0xFF)
        val qClass = ((payload[pos + 2].toInt() and 0xFF) shl 8) or (payload[pos + 3].toInt() and 0xFF)
        return DnsQuestion(
            transactionId = txId,
            flags = flags,
            domain = sb.toString(),
            qType = qType,
            qClass = qClass,
            questionEndOffset = (pos + 4) - offset
        )
    }

    fun parseDnsResponseQuestion(
        payload: ByteArray,
        offset: Int = 0,
        length: Int = payload.size - offset
    ): DnsQuestion? {
        if (offset < 0 || length < 12 || offset + length > payload.size) return null
        val end = offset + length
        val txId = ((payload[offset].toInt() and 0xFF) shl 8) or (payload[offset + 1].toInt() and 0xFF)
        val flags = ((payload[offset + 2].toInt() and 0xFF) shl 8) or (payload[offset + 3].toInt() and 0xFF)
        val qdCount = ((payload[offset + 4].toInt() and 0xFF) shl 8) or (payload[offset + 5].toInt() and 0xFF)
        if (qdCount < 1) return null

        val nameRes = readDnsName(payload, offset, end, offset + 12) ?: return null
        val pos = nameRes.nextOffset
        if (pos + 4 > end) return null
        val qType = ((payload[pos].toInt() and 0xFF) shl 8) or (payload[pos + 1].toInt() and 0xFF)
        val qClass = ((payload[pos + 2].toInt() and 0xFF) shl 8) or (payload[pos + 3].toInt() and 0xFF)
        return DnsQuestion(
            transactionId = txId,
            flags = flags,
            domain = nameRes.name,
            qType = qType,
            qClass = qClass,
            questionEndOffset = (pos + 4) - offset
        )
    }

    fun buildNxDomainFromResponse(
        response: ByteArray,
        offset: Int = 0,
        length: Int = response.size - offset
    ): ByteArray? {
        val question = parseDnsResponseQuestion(response, offset, length) ?: return null
        return buildNxDomainResponse(response, offset, length, question)
    }

    fun buildNxDomainResponse(queryPayload: ByteArray, queryLength: Int, question: DnsQuestion): ByteArray =
        buildNxDomainResponse(queryPayload, 0, queryLength, question)

    fun buildNxDomainResponse(
        queryPayload: ByteArray,
        offset: Int,
        queryLength: Int,
        question: DnsQuestion
    ): ByteArray {
        val safeLen = queryLength.coerceAtMost(queryPayload.size - offset).coerceAtLeast(12)
        val respLen = question.questionEndOffset.coerceAtMost(safeLen)
        val resp = ByteArray(respLen)
        System.arraycopy(queryPayload, offset, resp, 0, respLen)

        // QR=1 (0x8000), preserve OPCODE & RD (0x7900), RA=1 (0x0080), RCODE=3 NXDOMAIN (0x0003)
        val respFlags = 0x8083 or (question.flags and 0x7900)
        resp[2] = ((respFlags ushr 8) and 0xFF).toByte()
        resp[3] = (respFlags and 0xFF).toByte()

        // QDCOUNT = 1, ANCOUNT = 0, NSCOUNT = 0, ARCOUNT = 0
        resp[4] = 0
        resp[5] = 1
        resp[6] = 0
        resp[7] = 0
        resp[8] = 0
        resp[9] = 0
        resp[10] = 0
        resp[11] = 0

        return resp
    }

    fun parseIpv4UdpPacket(packet: ByteArray, length: Int): ParsedIpv4UdpPacket? {
        if (length < 28 || length > packet.size) return null
        val version = (packet[0].toInt() ushr 4) and 0x0F
        if (version != 4) return null
        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (ihl < 20 || ihl + 8 > length) return null
        val totalLen = ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF)
        val effectiveLen = totalLen.coerceIn(ihl + 8, length)
        val protocol = packet[9].toInt() and 0xFF
        if (protocol != 17) return null

        val srcIp = ByteArray(4)
        val dstIp = ByteArray(4)
        System.arraycopy(packet, 12, srcIp, 0, 4)
        System.arraycopy(packet, 16, dstIp, 0, 4)

        val srcPort = ((packet[ihl].toInt() and 0xFF) shl 8) or (packet[ihl + 1].toInt() and 0xFF)
        val dstPort = ((packet[ihl + 2].toInt() and 0xFF) shl 8) or (packet[ihl + 3].toInt() and 0xFF)
        val udpLen = ((packet[ihl + 4].toInt() and 0xFF) shl 8) or (packet[ihl + 5].toInt() and 0xFF)
        val payloadOffset = ihl + 8
        val payloadLen = (udpLen - 8).coerceAtMost(effectiveLen - payloadOffset)
        if (payloadLen <= 0) return null

        return ParsedIpv4UdpPacket(
            srcIp = srcIp,
            dstIp = dstIp,
            srcPort = srcPort,
            dstPort = dstPort,
            ihl = ihl,
            totalLen = effectiveLen,
            payloadOffset = payloadOffset,
            payloadLen = payloadLen
        )
    }

    fun buildIpv4UdpPacket(
        srcIp: ByteArray,
        dstIp: ByteArray,
        srcPort: Int,
        dstPort: Int,
        udpPayload: ByteArray,
        udpPayloadLen: Int = udpPayload.size,
        udpPayloadOffset: Int = 0
    ): ByteArray {
        val ipHeaderLen = 20
        val udpHeaderLen = 8
        val totalUdpLen = udpHeaderLen + udpPayloadLen
        val totalIpLen = ipHeaderLen + totalUdpLen
        val out = ByteArray(totalIpLen)

        // IPv4 Header
        out[0] = 0x45.toByte()
        out[1] = 0
        out[2] = ((totalIpLen ushr 8) and 0xFF).toByte()
        out[3] = (totalIpLen and 0xFF).toByte()
        out[4] = 0
        out[5] = 1
        out[6] = 0x40.toByte() // Don't fragment
        out[7] = 0
        out[8] = 64 // TTL
        out[9] = 17 // UDP
        out[10] = 0
        out[11] = 0
        System.arraycopy(srcIp, 0, out, 12, 4)
        System.arraycopy(dstIp, 0, out, 16, 4)

        val ipChecksum = computeIpv4Checksum(out, 0, ipHeaderLen)
        out[10] = ((ipChecksum ushr 8) and 0xFF).toByte()
        out[11] = (ipChecksum and 0xFF).toByte()

        // UDP Header
        out[20] = ((srcPort ushr 8) and 0xFF).toByte()
        out[21] = (srcPort and 0xFF).toByte()
        out[22] = ((dstPort ushr 8) and 0xFF).toByte()
        out[23] = (dstPort and 0xFF).toByte()
        out[24] = ((totalUdpLen ushr 8) and 0xFF).toByte()
        out[25] = (totalUdpLen and 0xFF).toByte()
        out[26] = 0
        out[27] = 0
        System.arraycopy(udpPayload, udpPayloadOffset, out, 28, udpPayloadLen)

        val udpChecksum = computeUdpChecksum(srcIp, dstIp, out, 20, totalUdpLen)
        out[26] = ((udpChecksum ushr 8) and 0xFF).toByte()
        out[27] = (udpChecksum and 0xFF).toByte()

        return out
    }

    fun buildIpv4UdpResponse(
        request: ParsedIpv4UdpPacket,
        udpPayload: ByteArray,
        udpPayloadLen: Int = udpPayload.size
    ): ByteArray = buildIpv4UdpPacket(
        srcIp = request.dstIp,
        dstIp = request.srcIp,
        srcPort = request.dstPort,
        dstPort = request.srcPort,
        udpPayload = udpPayload,
        udpPayloadLen = udpPayloadLen,
        udpPayloadOffset = 0
    )

    fun rewriteIpv4UdpAddresses(
        packet: ByteArray,
        length: Int,
        newSrcIp: ByteArray?,
        newDstIp: ByteArray?,
        preParsed: ParsedIpv4UdpPacket? = null
    ): ByteArray? {
        val parsed = preParsed ?: parseIpv4UdpPacket(packet, length) ?: return null
        return buildIpv4UdpPacket(
            srcIp = newSrcIp ?: parsed.srcIp,
            dstIp = newDstIp ?: parsed.dstIp,
            srcPort = parsed.srcPort,
            dstPort = parsed.dstPort,
            udpPayload = packet,
            udpPayloadLen = parsed.payloadLen,
            udpPayloadOffset = parsed.payloadOffset
        )
    }

    /**
     * If a client sends a TCP SYN to the fake TUN DNS IP (e.g. 10.111.222.1:53)
     * while in standalone DNS-only mode, respond with TCP RST+ACK so it immediately
     * falls back to UDP without stalling.
     */
    fun buildTcpRstForSynIfMatching(packet: ByteArray, length: Int, targetIp: ByteArray, targetPort: Int): ByteArray? {
        if (length < 40 || length > packet.size) return null
        val version = (packet[0].toInt() ushr 4) and 0x0F
        if (version != 4) return null
        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (ihl < 20 || ihl + 20 > length) return null
        if ((packet[9].toInt() and 0xFF) != 6) return null
        for (i in 0 until 4) {
            if (packet[16 + i] != targetIp[i]) return null
        }
        val dstPort = ((packet[ihl + 2].toInt() and 0xFF) shl 8) or (packet[ihl + 3].toInt() and 0xFF)
        if (dstPort != targetPort) return null

        val tcpFlags = packet[ihl + 13].toInt() and 0xFF
        val isSynOnly = (tcpFlags and 0x02) != 0 && (tcpFlags and 0x04) == 0
        if (!isSynOnly) return null

        val srcPort = ((packet[ihl].toInt() and 0xFF) shl 8) or (packet[ihl + 1].toInt() and 0xFF)
        val seq = ByteBuffer.wrap(packet, ihl + 4, 4).int

        val out = ByteArray(40)
        // IPv4 Header
        out[0] = 0x45.toByte()
        out[2] = 0
        out[3] = 40
        out[6] = 0x40.toByte()
        out[8] = 64
        out[9] = 6 // TCP
        System.arraycopy(packet, 16, out, 12, 4) // new src = old dst
        System.arraycopy(packet, 12, out, 16, 4) // new dst = old src
        val ipCsum = computeIpv4Checksum(out, 0, 20)
        out[10] = ((ipCsum ushr 8) and 0xFF).toByte()
        out[11] = (ipCsum and 0xFF).toByte()

        // TCP Header (RST + ACK)
        val tcpBuf = ByteBuffer.wrap(out, 20, 20)
        tcpBuf.putShort(dstPort.toShort())
        tcpBuf.putShort(srcPort.toShort())
        tcpBuf.putInt(0)
        tcpBuf.putInt(seq + 1)
        out[32] = 0x50.toByte() // data offset 5 (20 bytes)
        out[33] = 0x14.toByte() // RST | ACK
        out[34] = 0
        out[35] = 0

        val srcIp = ByteArray(4).apply { System.arraycopy(out, 12, this, 0, 4) }
        val dstIp = ByteArray(4).apply { System.arraycopy(out, 16, this, 0, 4) }
        val tcpCsum = computeTransportChecksum(srcIp, dstIp, 6, out, 20, 20)
        out[36] = ((tcpCsum ushr 8) and 0xFF).toByte()
        out[37] = (tcpCsum and 0xFF).toByte()
        return out
    }

    /**
     * Responds with TCP RST+ACK to any TCP SYN targeting ports (e.g. 53 DNS or 853 DoT)
     * across IPv4 and IPv6 on the TUN interface, so clients/netd immediately fall back
     * to UDP port 53 without stalling.
     */
    fun buildTcpRstForSyn(packet: ByteArray, length: Int, targetPorts: Set<Int> = setOf(53, 853)): ByteArray? {
        if (length < 40 || length > packet.size) return null
        val version = (packet[0].toInt() ushr 4) and 0x0F

        if (version == 4) {
            val ihl = (packet[0].toInt() and 0x0F) * 4
            if (ihl < 20 || ihl + 20 > length) return null
            if ((packet[9].toInt() and 0xFF) != 6) return null // TCP
            val dstPort = ((packet[ihl + 2].toInt() and 0xFF) shl 8) or (packet[ihl + 3].toInt() and 0xFF)
            if (!targetPorts.contains(dstPort)) return null

            val tcpFlags = packet[ihl + 13].toInt() and 0xFF
            val isSynOnly = (tcpFlags and 0x02) != 0 && (tcpFlags and 0x04) == 0
            if (!isSynOnly) return null

            val srcPort = ((packet[ihl].toInt() and 0xFF) shl 8) or (packet[ihl + 1].toInt() and 0xFF)
            val seq = ByteBuffer.wrap(packet, ihl + 4, 4).int

            val out = ByteArray(40)
            out[0] = 0x45.toByte()
            out[2] = 0
            out[3] = 40
            out[6] = 0x40.toByte()
            out[8] = 64
            out[9] = 6 // TCP
            System.arraycopy(packet, 16, out, 12, 4) // new src = old dst
            System.arraycopy(packet, 12, out, 16, 4) // new dst = old src
            val ipCsum = computeIpv4Checksum(out, 0, 20)
            out[10] = ((ipCsum ushr 8) and 0xFF).toByte()
            out[11] = (ipCsum and 0xFF).toByte()

            val tcpBuf = ByteBuffer.wrap(out, 20, 20)
            tcpBuf.putShort(dstPort.toShort())
            tcpBuf.putShort(srcPort.toShort())
            tcpBuf.putInt(0)
            tcpBuf.putInt(seq + 1)
            out[32] = 0x50.toByte()
            out[33] = 0x14.toByte() // RST | ACK

            val srcIp = ByteArray(4).apply { System.arraycopy(out, 12, this, 0, 4) }
            val dstIp = ByteArray(4).apply { System.arraycopy(out, 16, this, 0, 4) }
            val tcpCsum = computeTransportChecksum(srcIp, dstIp, 6, out, 20, 20)
            out[36] = ((tcpCsum ushr 8) and 0xFF).toByte()
            out[37] = (tcpCsum and 0xFF).toByte()
            return out
        } else if (version == 6) {
            if (length < 60) return null
            if ((packet[6].toInt() and 0xFF) != 6) return null // TCP
            val dstPort = ((packet[42].toInt() and 0xFF) shl 8) or (packet[43].toInt() and 0xFF)
            if (!targetPorts.contains(dstPort)) return null

            val tcpFlags = packet[40 + 13].toInt() and 0xFF
            val isSynOnly = (tcpFlags and 0x02) != 0 && (tcpFlags and 0x04) == 0
            if (!isSynOnly) return null

            val srcPort = ((packet[40].toInt() and 0xFF) shl 8) or (packet[41].toInt() and 0xFF)
            val seq = ByteBuffer.wrap(packet, 44, 4).int

            val out = ByteArray(60)
            out[0] = 0x60.toByte()
            out[4] = 0
            out[5] = 20
            out[6] = 6 // TCP
            out[7] = 64
            System.arraycopy(packet, 24, out, 8, 16) // new src = old dst
            System.arraycopy(packet, 8, out, 24, 16) // new dst = old src

            val tcpBuf = ByteBuffer.wrap(out, 40, 20)
            tcpBuf.putShort(dstPort.toShort())
            tcpBuf.putShort(srcPort.toShort())
            tcpBuf.putInt(0)
            tcpBuf.putInt(seq + 1)
            out[52] = 0x50.toByte()
            out[53] = 0x14.toByte() // RST | ACK

            val srcIp = ByteArray(16).apply { System.arraycopy(out, 8, this, 0, 16) }
            val dstIp = ByteArray(16).apply { System.arraycopy(out, 24, this, 0, 16) }
            val tcpCsum = computeIpv6TransportChecksum(srcIp, dstIp, 6, out, 40, 20)
            out[56] = ((tcpCsum ushr 8) and 0xFF).toByte()
            out[57] = (tcpCsum and 0xFF).toByte()
            return out
        }
        return null
    }

    fun parseIpv6UdpPacket(packet: ByteArray, length: Int): ParsedIpv6UdpPacket? {
        if (length < 48 || length > packet.size) return null
        val version = (packet[0].toInt() ushr 4) and 0x0F
        if (version != 6) return null
        val nextHeader = packet[6].toInt() and 0xFF
        if (nextHeader != 17) return null // UDP
        val payloadLenField = ((packet[4].toInt() and 0xFF) shl 8) or (packet[5].toInt() and 0xFF)
        val effectiveLen = (payloadLenField + 40).coerceIn(48, length)

        val srcIp = ByteArray(16)
        val dstIp = ByteArray(16)
        System.arraycopy(packet, 8, srcIp, 0, 16)
        System.arraycopy(packet, 24, dstIp, 0, 16)

        val srcPort = ((packet[40].toInt() and 0xFF) shl 8) or (packet[41].toInt() and 0xFF)
        val dstPort = ((packet[42].toInt() and 0xFF) shl 8) or (packet[43].toInt() and 0xFF)
        val udpLen = ((packet[44].toInt() and 0xFF) shl 8) or (packet[45].toInt() and 0xFF)
        val payloadOffset = 48
        val payloadLen = (udpLen - 8).coerceAtMost(effectiveLen - payloadOffset)
        if (payloadLen <= 0) return null

        return ParsedIpv6UdpPacket(
            srcIp = srcIp,
            dstIp = dstIp,
            srcPort = srcPort,
            dstPort = dstPort,
            payloadOffset = payloadOffset,
            payloadLen = payloadLen
        )
    }

    fun buildIpv6UdpPacket(
        srcIp: ByteArray,
        dstIp: ByteArray,
        srcPort: Int,
        dstPort: Int,
        udpPayload: ByteArray,
        udpPayloadLen: Int = udpPayload.size,
        udpPayloadOffset: Int = 0
    ): ByteArray {
        val totalUdpLen = 8 + udpPayloadLen
        val totalIpv6Len = 40 + totalUdpLen
        val out = ByteArray(totalIpv6Len)

        out[0] = 0x60.toByte()
        out[4] = ((totalUdpLen ushr 8) and 0xFF).toByte()
        out[5] = (totalUdpLen and 0xFF).toByte()
        out[6] = 17 // UDP
        out[7] = 64
        System.arraycopy(srcIp, 0, out, 8, 16)
        System.arraycopy(dstIp, 0, out, 24, 16)

        out[40] = ((srcPort ushr 8) and 0xFF).toByte()
        out[41] = (srcPort and 0xFF).toByte()
        out[42] = ((dstPort ushr 8) and 0xFF).toByte()
        out[43] = (dstPort and 0xFF).toByte()
        out[44] = ((totalUdpLen ushr 8) and 0xFF).toByte()
        out[45] = (totalUdpLen and 0xFF).toByte()

        System.arraycopy(udpPayload, udpPayloadOffset, out, 48, udpPayloadLen)

        val udpChecksum = computeIpv6TransportChecksum(srcIp, dstIp, 17, out, 40, totalUdpLen)
        out[46] = ((udpChecksum ushr 8) and 0xFF).toByte()
        out[47] = (udpChecksum and 0xFF).toByte()
        return out
    }

    fun buildIpv6UdpResponse(
        request: ParsedIpv6UdpPacket,
        udpPayload: ByteArray,
        udpPayloadLen: Int = udpPayload.size,
        udpPayloadOffset: Int = 0
    ): ByteArray = buildIpv6UdpPacket(
        srcIp = request.dstIp,
        dstIp = request.srcIp,
        srcPort = request.dstPort,
        dstPort = request.srcPort,
        udpPayload = udpPayload,
        udpPayloadLen = udpPayloadLen,
        udpPayloadOffset = udpPayloadOffset
    )

    fun rewriteIpv6UdpAddresses(
        packet: ByteArray,
        length: Int,
        newSrcIp: ByteArray?,
        newDstIp: ByteArray?,
        preParsed: ParsedIpv6UdpPacket? = null
    ): ByteArray? {
        val parsed = preParsed ?: parseIpv6UdpPacket(packet, length) ?: return null
        return buildIpv6UdpPacket(
            srcIp = newSrcIp ?: parsed.srcIp,
            dstIp = newDstIp ?: parsed.dstIp,
            srcPort = parsed.srcPort,
            dstPort = parsed.dstPort,
            udpPayload = packet,
            udpPayloadLen = parsed.payloadLen,
            udpPayloadOffset = parsed.payloadOffset
        )
    }

    private val DOH_BLOCKED_IPV4_PREFIXES: Set<Long> = setOf(
        0x01010101L, // 1.1.1.1
        0x01000001L, // 1.0.0.1
        0x01010102L, // 1.1.1.2
        0x01000002L, // 1.0.0.2
        0x01010103L, // 1.1.1.3
        0x01000003L, // 1.0.0.3
        0x08080808L, // 8.8.8.8
        0x08080404L, // 8.8.4.4
        0x09090909L, // 9.9.9.9
        0x95707070L, // 149.112.112.112
        0x5E8C0E0EL, // 94.140.14.14
        0x5E8C0F0FL, // 94.140.15.15
        0xD043DEDEL, // 208.67.222.222
        0xD043DCDCL  // 208.67.220.220
    )

    private val DOH_BLOCKED_IPV6_ADDRS: List<ByteArray> = listOf(
        byteArrayOf(0x26, 0x06, 0x47, 0x00, 0x47, 0x00, 0, 0, 0, 0, 0, 0, 0, 0, 0x11, 0x11), // 2606:4700:4700::1111
        byteArrayOf(0x26, 0x06, 0x47, 0x00, 0x47, 0x00, 0, 0, 0, 0, 0, 0, 0, 0, 0x10, 0x01), // 2606:4700:4700::1001
        byteArrayOf(0x20, 0x01, 0x48, 0x60, 0x48, 0x60, 0, 0, 0, 0, 0, 0, 0, 0, 0x88.toByte(), 0x88.toByte()), // 2001:4860:4860::8888
        byteArrayOf(0x20, 0x01, 0x48, 0x60, 0x48, 0x60, 0, 0, 0, 0, 0, 0, 0, 0, 0x88.toByte(), 0x44), // 2001:4860:4860::8844
        byteArrayOf(0x26, 0x20, 0x00, 0xFE.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xFE.toByte()), // 2620:fe::fe
        byteArrayOf(0x26, 0x20, 0x00, 0xFE.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x09), // 2620:fe::9
        byteArrayOf(0x2A, 0x10, 0x50, 0xC0.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0x0A, 0xD1.toByte(), 0, 0xFF.toByte()), // 2a10:50c0::ad1:ff
        byteArrayOf(0x2A, 0x10, 0x50, 0xC0.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0x0A, 0xD2.toByte(), 0, 0xFF.toByte())  // 2a10:50c0::ad2:ff
    )

    private fun isKnownDohIpv4(packet: ByteArray, ipOffset: Int): Boolean {
        val ipVal = ((packet[ipOffset].toLong() and 0xFFL) shl 24) or
            ((packet[ipOffset + 1].toLong() and 0xFFL) shl 16) or
            ((packet[ipOffset + 2].toLong() and 0xFFL) shl 8) or
            (packet[ipOffset + 3].toLong() and 0xFFL)
        return ipVal in DOH_BLOCKED_IPV4_PREFIXES
    }

    private fun isKnownDohIpv6(packet: ByteArray, ipOffset: Int): Boolean {
        for (addr in DOH_BLOCKED_IPV6_ADDRS) {
            var matched = true
            for (i in 0 until 16) {
                if (packet[ipOffset + i] != addr[i]) {
                    matched = false
                    break
                }
            }
            if (matched) return true
        }
        return false
    }

    /**
     * Enforces DoT/DoH bypass prevention on TUN packets:
     * - Blocks TCP/UDP 853 unconditionally (SYN gets TCP RST+ACK; non-SYN/UDP dropped).
     * - Blocks TCP/UDP 443 to known public DoH resolver IPs (SYN gets TCP RST+ACK; QUIC UDP/non-SYN dropped).
     * Returns null if allowed, Pair(true, tcpRstBytes) if a RST should be written to TUN,
     * or Pair(true, null) if the packet should simply be dropped.
     */
    fun checkDoHTunBypass(packet: ByteArray, length: Int): Pair<Boolean, ByteArray?>? {
        if (length < 28 || length > packet.size) return null
        val version = (packet[0].toInt() ushr 4) and 0x0F
        if (version == 4) {
            val ihl = (packet[0].toInt() and 0x0F) * 4
            if (ihl < 20 || ihl + 8 > length) return null
            val proto = packet[9].toInt() and 0xFF
            if (proto != 6 && proto != 17) return null
            val dstPort = ((packet[ihl + 2].toInt() and 0xFF) shl 8) or (packet[ihl + 3].toInt() and 0xFF)
            val isBlockedPort = dstPort == 853 || (dstPort == 443 && isKnownDohIpv4(packet, 16))
            if (!isBlockedPort) return null
            if (proto == 6 && ihl + 20 <= length) {
                val rst = buildTcpRstForSyn(packet, length, setOf(dstPort))
                return true to rst
            }
            return true to null
        } else if (version == 6) {
            if (length < 48) return null
            val nextHeader = packet[6].toInt() and 0xFF
            if (nextHeader != 6 && nextHeader != 17) return null
            val dstPort = ((packet[42].toInt() and 0xFF) shl 8) or (packet[43].toInt() and 0xFF)
            val isBlockedPort = dstPort == 853 || (dstPort == 443 && isKnownDohIpv6(packet, 24))
            if (!isBlockedPort) return null
            if (nextHeader == 6 && length >= 60) {
                val rst = buildTcpRstForSyn(packet, length, setOf(dstPort))
                return true to rst
            }
            return true to null
        }
        return null
    }

    fun buildDnsQuery(domain: String, txId: Int = 0x1234, qType: Int = 1): ByteArray {
        val labels = domain.trim('.').split('.')
        val out = ByteArrayOutputStream(64)
        out.write((txId ushr 8) and 0xFF)
        out.write(txId and 0xFF)
        out.write(0x01) // RD = 1
        out.write(0x00)
        out.write(0x00) // QDCOUNT = 1
        out.write(0x01)
        out.write(0x00); out.write(0x00) // ANCOUNT = 0
        out.write(0x00); out.write(0x00) // NSCOUNT = 0
        out.write(0x00); out.write(0x00) // ARCOUNT = 0
        for (label in labels) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0x00) // root label terminator
        out.write((qType ushr 8) and 0xFF)
        out.write(qType and 0xFF)
        out.write(0x00) // QCLASS = 1 (IN)
        out.write(0x01)
        return out.toByteArray()
    }

    fun parseDnsResponseRcode(payload: ByteArray, length: Int): Int? {
        if (length < 4 || length > payload.size) return null
        return payload[3].toInt() and 0x0F
    }

    /**
     * Parses a wire DNS response and returns the minimum positive TTL (in seconds)
     * across all answer records when RCODE == 0 (NOERROR), TC == 0, and ANCOUNT >= 1.
     * Returns null if uncacheable, malformed, truncated, or TTL == 0.
     */
    fun extractMinAnswerTtlSec(response: ByteArray, length: Int = response.size): Long? {
        if (length < 12 || length > response.size) return null
        val flags = ((response[2].toInt() and 0xFF) shl 8) or (response[3].toInt() and 0xFF)
        val isResponse = (flags and 0x8000) != 0
        val isTruncated = (flags and 0x0200) != 0
        val rcode = flags and 0x000F
        if (!isResponse || isTruncated || rcode != 0) return null

        val qdCount = ((response[4].toInt() and 0xFF) shl 8) or (response[5].toInt() and 0xFF)
        val anCount = ((response[6].toInt() and 0xFF) shl 8) or (response[7].toInt() and 0xFF)
        if (qdCount != 1 || anCount < 1) return null

        var pos = skipDnsName(response, 12, length) ?: return null
        if (pos + 4 > length) return null
        pos += 4 // QTYPE + QCLASS

        var minTtl = Long.MAX_VALUE
        for (i in 0 until anCount) {
            pos = skipDnsName(response, pos, length) ?: return null
            if (pos + 10 > length) return null
            val ttl = ((response[pos + 4].toLong() and 0xFFL) shl 24) or
                ((response[pos + 5].toLong() and 0xFFL) shl 16) or
                ((response[pos + 6].toLong() and 0xFFL) shl 8) or
                (response[pos + 7].toLong() and 0xFFL)
            val rdLen = ((response[pos + 8].toInt() and 0xFF) shl 8) or
                (response[pos + 9].toInt() and 0xFF)
            pos += 10 + rdLen
            if (pos > length) return null
            if (ttl < minTtl) minTtl = ttl
        }

        return if (minTtl > 0L && minTtl != Long.MAX_VALUE) minTtl else null
    }

    /**
     * Extracts all CNAME target domain names from a wire DNS response Answer section.
     * Enforces strict bounds and compression-pointer loop protection against crafted responses.
     */
    fun extractCnameTargets(
        response: ByteArray,
        offset: Int = 0,
        length: Int = response.size - offset
    ): List<String> {
        if (offset < 0 || length < 12 || offset + length > response.size) return emptyList()
        val end = offset + length
        val flags = ((response[offset + 2].toInt() and 0xFF) shl 8) or (response[offset + 3].toInt() and 0xFF)
        val isResponse = (flags and 0x8000) != 0
        val rcode = flags and 0x000F
        if (!isResponse || rcode != 0) return emptyList()

        val qdCount = ((response[offset + 4].toInt() and 0xFF) shl 8) or (response[offset + 5].toInt() and 0xFF)
        val anCount = ((response[offset + 6].toInt() and 0xFF) shl 8) or (response[offset + 7].toInt() and 0xFF)
        if (qdCount < 1 || anCount < 1 || qdCount > 16 || anCount > 64) return emptyList()

        var pos = offset + 12
        for (i in 0 until qdCount) {
            pos = skipDnsName(response, pos, end) ?: return emptyList()
            if (pos + 4 > end) return emptyList()
            pos += 4
        }

        val cnames = ArrayList<String>(4)
        for (i in 0 until anCount) {
            pos = skipDnsName(response, pos, end) ?: break
            if (pos + 10 > end) break
            val rrType = ((response[pos].toInt() and 0xFF) shl 8) or (response[pos + 1].toInt() and 0xFF)
            val rdLen = ((response[pos + 8].toInt() and 0xFF) shl 8) or (response[pos + 9].toInt() and 0xFF)
            val rdataStart = pos + 10
            val rdataEnd = rdataStart + rdLen
            if (rdataEnd > end) break

            if (rrType == 5 && rdLen > 0) {
                val target = readDnsName(response, offset, rdataEnd, rdataStart, end)
                if (target != null && target.name.isNotBlank()) {
                    cnames.add(target.name)
                }
            }
            pos = rdataEnd
        }
        return cnames
    }

    private data class ReadDnsNameResult(
        val name: String,
        val nextOffset: Int
    )

    private fun readDnsName(
        buf: ByteArray,
        msgStart: Int,
        msgEnd: Int,
        startOffset: Int,
        pointerBoundEnd: Int = msgEnd
    ): ReadDnsNameResult? {
        val sb = StringBuilder(64)
        var pos = startOffset
        var endAfterFirstName = -1
        var jumped = false
        var labelSteps = 0
        var jumps = 0
        val visitedPointers = HashSet<Int>(8)

        while (pos < pointerBoundEnd && labelSteps++ < 128) {
            val len = buf[pos].toInt() and 0xFF
            if (len == 0) {
                if (!jumped) endAfterFirstName = pos + 1
                return ReadDnsNameResult(sb.toString(), if (endAfterFirstName >= 0) endAfterFirstName else pos + 1)
            }
            if ((len and 0xC0) == 0xC0) {
                if (pos + 1 >= pointerBoundEnd || jumps++ >= 16) return null
                val ptr = ((len and 0x3F) shl 8) or (buf[pos + 1].toInt() and 0xFF)
                val target = msgStart + ptr
                if (target < msgStart || target >= pointerBoundEnd || target >= pos && !visitedPointers.add(target)) {
                    if (!visitedPointers.add(target)) return null
                }
                if (target < msgStart || target >= pointerBoundEnd) return null
                visitedPointers.add(target)
                if (!jumped) endAfterFirstName = pos + 2
                jumped = true
                pos = target
                continue
            }
            if ((len and 0xC0) != 0) return null
            if (pos + 1 + len > pointerBoundEnd) return null
            if (sb.isNotEmpty()) sb.append('.')
            for (i in 0 until len) {
                sb.append((buf[pos + 1 + i].toInt() and 0xFF).toChar())
            }
            pos += 1 + len
            if (sb.length > 255) return null
        }
        return null
    }

    private fun skipDnsName(buf: ByteArray, startOffset: Int, length: Int): Int? {
        var pos = startOffset
        var steps = 0
        while (pos < length && steps++ < 128) {
            val len = buf[pos].toInt() and 0xFF
            if (len == 0) return pos + 1
            if ((len and 0xC0) == 0xC0) {
                return if (pos + 2 <= length) pos + 2 else null
            }
            if ((len and 0xC0) != 0) return null
            pos += 1 + len
        }
        return null
    }

    private fun computeIpv4Checksum(buf: ByteArray, offset: Int, len: Int): Int {
        var sum = 0
        var i = offset
        while (i < offset + len) {
            if (i != offset + 10) {
                val word = ((buf[i].toInt() and 0xFF) shl 8) or (buf[i + 1].toInt() and 0xFF)
                sum += word
                if ((sum and 0xFFFF0000.toInt()) != 0) {
                    sum = (sum and 0xFFFF) + (sum ushr 16)
                }
            }
            i += 2
        }
        return sum.inv() and 0xFFFF
    }

    private fun computeUdpChecksum(
        srcIp: ByteArray,
        dstIp: ByteArray,
        udpSegment: ByteArray,
        offset: Int,
        length: Int
    ): Int {
        val csum = computeTransportChecksum(srcIp, dstIp, 17, udpSegment, offset, length)
        return if (csum == 0) 0xFFFF else csum
    }

    private fun computeTransportChecksum(
        srcIp: ByteArray,
        dstIp: ByteArray,
        proto: Int,
        segment: ByteArray,
        offset: Int,
        length: Int
    ): Int {
        var sum = 0
        for (i in 0 until 4 step 2) {
            sum += ((srcIp[i].toInt() and 0xFF) shl 8) or (srcIp[i + 1].toInt() and 0xFF)
            sum += ((dstIp[i].toInt() and 0xFF) shl 8) or (dstIp[i + 1].toInt() and 0xFF)
        }
        sum += proto
        sum += length

        var i = offset
        val end = offset + length
        while (i + 1 < end) {
            val word = ((segment[i].toInt() and 0xFF) shl 8) or (segment[i + 1].toInt() and 0xFF)
            sum += word
            i += 2
        }
        if (i < end) {
            sum += (segment[i].toInt() and 0xFF) shl 8
        }
        while ((sum ushr 16) != 0) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        return sum.inv() and 0xFFFF
    }

    private fun computeIpv6TransportChecksum(
        srcIp: ByteArray,
        dstIp: ByteArray,
        proto: Int,
        segment: ByteArray,
        offset: Int,
        length: Int
    ): Int {
        var sum = 0
        for (i in 0 until 16 step 2) {
            sum += ((srcIp[i].toInt() and 0xFF) shl 8) or (srcIp[i + 1].toInt() and 0xFF)
            sum += ((dstIp[i].toInt() and 0xFF) shl 8) or (dstIp[i + 1].toInt() and 0xFF)
        }
        sum += (length ushr 16) and 0xFFFF
        sum += length and 0xFFFF
        sum += proto and 0xFFFF

        var i = offset
        val end = offset + length
        while (i + 1 < end) {
            val word = ((segment[i].toInt() and 0xFF) shl 8) or (segment[i + 1].toInt() and 0xFF)
            sum += word
            i += 2
        }
        if (i < end) {
            sum += (segment[i].toInt() and 0xFF) shl 8
        }
        while ((sum ushr 16) != 0) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        val csum = sum.inv() and 0xFFFF
        return if (csum == 0) 0xFFFF else csum
    }
}
