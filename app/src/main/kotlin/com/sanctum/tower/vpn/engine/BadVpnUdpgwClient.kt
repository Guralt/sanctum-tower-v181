package com.sanctum.tower.vpn.engine

import android.util.Log
import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.Session
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class BadVpnUdpgwClient(
    private val primaryPort: Int = 7200,
    private val fallbackPort: Int = 446
) {

    companion object {
        private const val TAG = "BadVpnUdpgwClient"
        private const val PROBE_TIMEOUT_MS = 1_500
        private const val KEEPALIVE_INTERVAL_MS = 25_000L

        private const val FLAG_KEEPALIVE = 0x01
        private const val FLAG_REBIND = 0x02
        private const val FLAG_DNS = 0x04
        private const val FLAG_IPV6 = 0x08
    }

    fun interface UdpPacketListener {
        fun onPacket(srcAddress: InetAddress, srcPort: Int, payload: ByteArray)
    }

    private val _activePort = MutableStateFlow<Int?>(null)
    val activePort: StateFlow<Int?> = _activePort.asStateFlow()

    private val _tcpOnlyFallback = MutableStateFlow(false)
    val tcpOnlyFallback: StateFlow<Boolean> = _tcpOnlyFallback.asStateFlow()

    private val writeLock = Any()
    private val lifecycleLock = Any()
    private val running = AtomicBoolean(false)

    private var channel: ChannelDirectTCPIP? = null
    private var outputStream: OutputStream? = null
    private var readerThread: Thread? = null
    private var keepAliveThread: Thread? = null

    private val listeners = ConcurrentHashMap<Int, UdpPacketListener>()

    fun connectWithFallback(
        session: Session,
        primary: Int = primaryPort,
        fallback: Int = fallbackPort
    ): Int? = connectWithPortList(session, listOf(primary, fallback))

    fun connectWithPortList(
        session: Session,
        ports: List<Int>
    ): Int? {
        disconnect()
        val candidates = ports.filter { it in 1..65535 }.distinct()
            .ifEmpty { listOf(primaryPort, fallbackPort).filter { it in 1..65535 }.distinct() }
        for (port in candidates) {
            val established = tryOpenAndVerify(session, port)
            if (established != null) {
                synchronized(lifecycleLock) {
                    channel = established.first
                    outputStream = established.second
                    running.set(true)
                    _activePort.value = port
                    _tcpOnlyFallback.value = false
                    startReaderLoop(established.third, port)
                    startKeepAliveLoop()
                }
                Log.i(TAG, "BadVPN UDPGW active on 127.0.0.1:$port")
                return port
            }
        }

        _activePort.value = null
        _tcpOnlyFallback.value = true
        Log.w(TAG, "BadVPN UDPGW unreachable on ports $candidates; continuing in TCP-only mode")
        return null
    }

    fun registerListener(connId: Int, listener: UdpPacketListener) {
        listeners[connId and 0xFFFF] = listener
    }

    fun unregisterListener(connId: Int) {
        listeners.remove(connId and 0xFFFF)
    }

    fun sendUdp(
        connId: Int,
        dstAddress: InetAddress,
        dstPort: Int,
        payload: ByteArray,
        length: Int = payload.size,
        rebind: Boolean = false
    ): Boolean {
        if (!running.get() || _activePort.value == null) return false
        val addrBytes = dstAddress.address
        val isIpv6 = dstAddress is Inet6Address || addrBytes.size == 16
        var flags = 0
        if (rebind) flags = flags or FLAG_REBIND
        if (dstPort == 53) flags = flags or FLAG_DNS
        if (isIpv6) flags = flags or FLAG_IPV6

        val bodyLen = 3 + addrBytes.size + 2 + length
        val frame = ByteArrayOutputStream(2 + bodyLen)

        // uint16le total length
        frame.write(bodyLen and 0xFF)
        frame.write((bodyLen ushr 8) and 0xFF)

        // uint8 flags + uint16le connId
        frame.write(flags and 0xFF)
        frame.write(connId and 0xFF)
        frame.write((connId ushr 8) and 0xFF)

        // address + uint16be port + UDP payload
        frame.write(addrBytes)
        frame.write((dstPort ushr 8) and 0xFF)
        frame.write(dstPort and 0xFF)
        frame.write(payload, 0, length)

        return synchronized(writeLock) {
            val os = outputStream ?: return false
            try {
                os.write(frame.toByteArray())
                os.flush()
                true
            } catch (t: Throwable) {
                Log.w(TAG, "UDPGW write failed: ${t.message}")
                false
            }
        }
    }

    fun disconnect() {
        running.set(false)
        val ch: ChannelDirectTCPIP?
        val rThread: Thread?
        val kThread: Thread?
        synchronized(lifecycleLock) {
            ch = channel
            channel = null
            outputStream = null
            rThread = readerThread
            readerThread = null
            kThread = keepAliveThread
            keepAliveThread = null
        }
        listeners.clear()
        kThread?.interrupt()
        runCatching { ch?.disconnect() }
        rThread?.interrupt()
        _activePort.value = null
        _tcpOnlyFallback.value = false
    }

    private fun tryOpenAndVerify(
        session: Session,
        port: Int
    ): Triple<ChannelDirectTCPIP, OutputStream, InputStream>? {
        var ch: ChannelDirectTCPIP? = null
        return try {
            val opened = session.openChannel("direct-tcpip") as ChannelDirectTCPIP
            ch = opened
            opened.setHost("127.0.0.1")
            opened.setPort(port)
            val input = opened.inputStream
            val output = opened.outputStream
            opened.connect(PROBE_TIMEOUT_MS)

            if (!opened.isConnected || opened.isClosed) {
                runCatching { opened.disconnect() }
                return null
            }

            // Send initial UDPGW KEEP_ALIVE frame (len=3, flags=0x01, connId=0) and ensure remote does not reset.
            val keepAlive = byteArrayOf(0x03, 0x00, FLAG_KEEPALIVE.toByte(), 0x00, 0x00)
            output.write(keepAlive)
            output.flush()
            Thread.sleep(120L)

            if (!opened.isConnected || opened.isClosed) {
                Log.w(TAG, "UDPGW port $port closed immediately after keepalive probe")
                runCatching { opened.disconnect() }
                return null
            }

            Triple(opened, output, input)
        } catch (t: Throwable) {
            Log.w(TAG, "UDPGW probe failed on 127.0.0.1:$port: ${t.message}")
            runCatching { ch?.disconnect() }
            null
        }
    }

    private fun startReaderLoop(rawInput: InputStream, port: Int) {
        readerThread = thread(start = true, isDaemon = true, name = "MirageUdpgwReader-$port") {
            val input = BufferedInputStream(rawInput, 16_384)
            try {
                while (running.get()) {
                    val b0 = input.read()
                    val b1 = input.read()
                    if (b0 < 0 || b1 < 0) break
                    val frameLen = (b0 and 0xFF) or ((b1 and 0xFF) shl 8)
                    if (frameLen < 3 || frameLen > 65500) {
                        Log.w(TAG, "Invalid UDPGW frame length: $frameLen")
                        break
                    }
                    val buf = ByteArray(frameLen)
                    readFully(input, buf, frameLen)

                    val flags = buf[0].toInt() and 0xFF
                    if ((flags and FLAG_KEEPALIVE) != 0) continue

                    val connId = (buf[1].toInt() and 0xFF) or ((buf[2].toInt() and 0xFF) shl 8)
                    val addrSize = if ((flags and FLAG_IPV6) != 0) 16 else 4
                    val headerSize = 3 + addrSize + 2
                    if (frameLen < headerSize) continue

                    val ipBytes = buf.copyOfRange(3, 3 + addrSize)
                    val srcAddr = InetAddress.getByAddress(ipBytes)
                    val srcPort = ((buf[3 + addrSize].toInt() and 0xFF) shl 8) or
                        (buf[3 + addrSize + 1].toInt() and 0xFF)
                    val payload = buf.copyOfRange(headerSize, frameLen)

                    listeners[connId]?.onPacket(srcAddr, srcPort, payload)
                }
            } catch (_: InterruptedException) {
                // Normal shutdown
            } catch (_: EOFException) {
                // Stream closed
            } catch (t: Throwable) {
                if (running.get()) {
                    Log.w(TAG, "UDPGW reader loop ended: ${t.message}")
                }
            } finally {
                if (running.get()) {
                    _activePort.value = null
                    _tcpOnlyFallback.value = true
                }
            }
        }
    }

    private fun startKeepAliveLoop() {
        keepAliveThread = thread(start = true, isDaemon = true, name = "MirageUdpgwKeepAlive") {
            val frame = byteArrayOf(0x03, 0x00, FLAG_KEEPALIVE.toByte(), 0x00, 0x00)
            try {
                while (running.get()) {
                    Thread.sleep(KEEPALIVE_INTERVAL_MS)
                    if (!running.get()) break
                    synchronized(writeLock) {
                        outputStream?.let { os ->
                            runCatching {
                                os.write(frame)
                                os.flush()
                            }
                        }
                    }
                }
            } catch (_: InterruptedException) {
                // Normal shutdown
            }
        }
    }

    private fun readFully(input: InputStream, dest: ByteArray, len: Int) {
        var offset = 0
        while (offset < len) {
            val read = input.read(dest, offset, len - offset)
            if (read < 0) throw EOFException("EOF in UDPGW frame")
            offset += read
        }
    }
}
