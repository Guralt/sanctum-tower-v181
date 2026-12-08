package com.sanctum.tower.vpn.engine

import android.util.Log
import com.jcraft.jsch.ChannelDirectTCPIP
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.BindException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class LocalSocks5Server(
    private val bindHost: String = "127.0.0.1",
    private val bindPort: Int = 1080,
    private val openDirectTcpIp: (host: String, port: Int) -> ChannelDirectTCPIP,
    private val udpgwClient: BadVpnUdpgwClient
) {

    companion object {
        private const val TAG = "LocalSocks5Server"
        private const val RELAY_BUFFER_BYTES = 16_384
        private const val SOCKS_VERSION = 0x05
        private const val AUTH_NONE = 0x00
        private const val AUTH_NO_ACCEPTABLE = 0xFF
        private const val CMD_CONNECT = 0x01
        private const val CMD_UDP_ASSOCIATE = 0x03
        private const val ATYP_IPV4 = 0x01
        private const val ATYP_DOMAIN = 0x03
        private const val ATYP_IPV6 = 0x04
        private const val REP_SUCCESS = 0x00
        private const val REP_GENERAL_FAILURE = 0x01
        private const val REP_COMMAND_NOT_SUPPORTED = 0x07
    }

    private val running = AtomicBoolean(false)
    private val udpConnSeq = AtomicInteger(1)
    private val scopeLock = Any()

    private var serverSocket: ServerSocket? = null
    private var serverScope: CoroutineScope? = null

    val isListening: Boolean
        get() = running.get() && serverSocket?.isClosed == false

    fun start() {
        stop()
        val boundSocket = bindWithRetry()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        synchronized(scopeLock) {
            serverSocket = boundSocket
            serverScope = scope
            running.set(true)
        }

        scope.launch {
            Log.i(TAG, "Local SOCKS5 relay listening on $bindHost:$bindPort")
            while (isActive && running.get()) {
                val client = try {
                    boundSocket.accept()
                } catch (_: Exception) {
                    break
                }
                launch {
                    handleClient(client, scope)
                }
            }
        }
    }

    fun isAccepting(): Boolean {
        if (!isListening) return false
        return runCatching {
            Socket().use { s ->
                s.connect(InetSocketAddress(bindHost, bindPort), 300)
                true
            }
        }.getOrDefault(false)
    }

    fun stop() {
        running.set(false)
        val sock: ServerSocket?
        val scope: CoroutineScope?
        synchronized(scopeLock) {
            sock = serverSocket
            serverSocket = null
            scope = serverScope
            serverScope = null
        }
        runCatching { sock?.close() }
        scope?.cancel()
    }

    private fun bindWithRetry(): ServerSocket {
        val addr = InetAddress.getByName(bindHost)
        var lastErr: Throwable? = null
        repeat(3) { attempt ->
            try {
                return ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(addr, bindPort), 128)
                }
            } catch (e: BindException) {
                lastErr = e
                if (attempt < 2) {
                    Thread.sleep(250L)
                }
            }
        }
        throw lastErr ?: BindException("Unable to bind SOCKS5 socket on $bindHost:$bindPort")
    }

    private fun handleClient(client: Socket, parentScope: CoroutineScope) {
        try {
            client.tcpNoDelay = true
            client.soTimeout = 30_000
            val input = client.getInputStream()
            val output = client.getOutputStream()

            // 1. Greeting: VER | NMETHODS | METHODS...
            val ver = input.read()
            if (ver != SOCKS_VERSION) {
                client.close()
                return
            }
            val nMethods = input.read()
            if (nMethods <= 0) {
                client.close()
                return
            }
            val methods = ByteArray(nMethods)
            readFully(input, methods)
            if (!methods.contains(AUTH_NONE.toByte())) {
                output.write(byteArrayOf(SOCKS_VERSION.toByte(), AUTH_NO_ACCEPTABLE.toByte()))
                output.flush()
                client.close()
                return
            }
            output.write(byteArrayOf(SOCKS_VERSION.toByte(), AUTH_NONE.toByte()))
            output.flush()

            // 2. Request: VER | CMD | RSV | ATYP | DST.ADDR | DST.PORT
            val reqHead = ByteArray(4)
            readFully(input, reqHead)
            if ((reqHead[0].toInt() and 0xFF) != SOCKS_VERSION) {
                client.close()
                return
            }
            val cmd = reqHead[1].toInt() and 0xFF
            val atyp = reqHead[3].toInt() and 0xFF
            val targetHost = readAddress(input, atyp) ?: run {
                sendReply(output, REP_GENERAL_FAILURE, 0)
                client.close()
                return
            }
            val portBytes = ByteArray(2)
            readFully(input, portBytes)
            val targetPort = ((portBytes[0].toInt() and 0xFF) shl 8) or (portBytes[1].toInt() and 0xFF)

            client.soTimeout = 0
            when (cmd) {
                CMD_CONNECT -> handleTcpConnect(client, input, output, targetHost, targetPort, parentScope)
                CMD_UDP_ASSOCIATE -> handleUdpAssociate(client, input, output, parentScope)
                else -> {
                    sendReply(output, REP_COMMAND_NOT_SUPPORTED, 0)
                    client.close()
                }
            }
        } catch (_: CancellationException) {
            runCatching { client.close() }
        } catch (_: EOFException) {
            runCatching { client.close() }
        } catch (t: Throwable) {
            Log.d(TAG, "SOCKS5 client closed: ${t.message}")
            runCatching { client.close() }
        }
    }

    private fun handleTcpConnect(
        client: Socket,
        clientIn: InputStream,
        clientOut: OutputStream,
        targetHost: String,
        targetPort: Int,
        parentScope: CoroutineScope
    ) {
        var sshChannel: ChannelDirectTCPIP? = null
        try {
            val channel = openDirectTcpIp(targetHost, targetPort)
            sshChannel = channel
            val remoteIn = channel.inputStream
            val remoteOut = channel.outputStream

            sendReply(clientOut, REP_SUCCESS, bindPort)

            val uploadJob: Job = parentScope.launch {
                val buf = ByteArray(RELAY_BUFFER_BYTES)
                try {
                    while (isActive && running.get()) {
                        val n = clientIn.read(buf)
                        if (n < 0) break
                        remoteOut.write(buf, 0, n)
                        remoteOut.flush()
                    }
                } catch (_: Exception) {
                    // Closed
                } finally {
                    runCatching { channel.disconnect() }
                    runCatching { client.close() }
                }
            }

            try {
                val buf = ByteArray(RELAY_BUFFER_BYTES)
                while (running.get()) {
                    val n = remoteIn.read(buf)
                    if (n < 0) break
                    clientOut.write(buf, 0, n)
                    clientOut.flush()
                }
            } finally {
                uploadJob.cancel()
                runCatching { channel.disconnect() }
                runCatching { client.close() }
            }
        } catch (t: Throwable) {
            runCatching { sshChannel?.disconnect() }
            runCatching { sendReply(clientOut, REP_GENERAL_FAILURE, 0) }
            runCatching { client.close() }
            Log.d(TAG, "CONNECT failed for $targetHost:$targetPort: ${t.message}")
        }
    }

    private fun handleUdpAssociate(
        controlSocket: Socket,
        controlIn: InputStream,
        controlOut: OutputStream,
        parentScope: CoroutineScope
    ) {
        val udpSocket = DatagramSocket(0, InetAddress.getByName(bindHost))
        val connId = (udpConnSeq.getAndIncrement() and 0xFFFE).coerceAtLeast(1)
        val clientPeerRef = java.util.concurrent.atomic.AtomicReference<SocketAddress?>(null)
        val closed = AtomicBoolean(false)

        udpgwClient.registerListener(connId) { srcAddr, srcPort, payload ->
            val peer = clientPeerRef.get() ?: return@registerListener
            if (closed.get()) return@registerListener
            val wrapped = buildSocks5UdpPacket(srcAddr, srcPort, payload)
            runCatching {
                udpSocket.send(DatagramPacket(wrapped, wrapped.size, peer))
            }
        }

        val udpLoopJob = parentScope.launch {
            val recvBuf = ByteArray(65_535)
            try {
                while (isActive && running.get() && !closed.get()) {
                    val pkt = DatagramPacket(recvBuf, recvBuf.size)
                    udpSocket.receive(pkt)
                    clientPeerRef.set(pkt.socketAddress)

                    val parsed = parseSocks5UdpPacket(pkt.data, pkt.length) ?: continue
                    val resolvedAddr = runCatching {
                        if (parsed.domain != null) {
                            InetAddress.getByName(parsed.domain)
                        } else {
                            parsed.address
                        }
                    }.getOrNull() ?: continue

                    udpgwClient.sendUdp(
                        connId = connId,
                        dstAddress = resolvedAddr,
                        dstPort = parsed.port,
                        payload = parsed.payload
                    )
                }
            } catch (_: Exception) {
                // UDP associate terminated
            }
        }

        try {
            sendReply(controlOut, REP_SUCCESS, udpSocket.localPort)
            val tmp = ByteArray(64)
            while (running.get() && controlIn.read(tmp) != -1) {
                // Keep TCP control connection alive until client drops UDP_ASSOCIATE.
            }
        } finally {
            closed.set(true)
            udpgwClient.unregisterListener(connId)
            udpLoopJob.cancel()
            runCatching { udpSocket.close() }
            runCatching { controlSocket.close() }
        }
    }

    private fun sendReply(out: OutputStream, rep: Int, port: Int) {
        val reply = byteArrayOf(
            SOCKS_VERSION.toByte(),
            rep.toByte(),
            0x00,
            ATYP_IPV4.toByte(),
            127, 0, 0, 1,
            ((port ushr 8) and 0xFF).toByte(),
            (port and 0xFF).toByte()
        )
        out.write(reply)
        out.flush()
    }

    private fun readAddress(input: InputStream, atyp: Int): String? = when (atyp) {
        ATYP_IPV4 -> {
            val b = ByteArray(4)
            readFully(input, b)
            InetAddress.getByAddress(b).hostAddress
        }
        ATYP_IPV6 -> {
            val b = ByteArray(16)
            readFully(input, b)
            InetAddress.getByAddress(b).hostAddress
        }
        ATYP_DOMAIN -> {
            val len = input.read()
            if (len <= 0) null else {
                val b = ByteArray(len)
                readFully(input, b)
                String(b, Charsets.UTF_8)
            }
        }
        else -> null
    }

    private data class ParsedSocks5Udp(
        val address: InetAddress?,
        val domain: String?,
        val port: Int,
        val payload: ByteArray
    )

    private fun parseSocks5UdpPacket(data: ByteArray, length: Int): ParsedSocks5Udp? {
        if (length < 10) return null
        val frag = data[2].toInt() and 0xFF
        if (frag != 0) return null // Fragmented SOCKS5 UDP not supported
        val atyp = data[3].toInt() and 0xFF
        var idx = 4
        var addr: InetAddress? = null
        var domain: String? = null
        when (atyp) {
            ATYP_IPV4 -> {
                if (length < idx + 4 + 2) return null
                addr = InetAddress.getByAddress(data.copyOfRange(idx, idx + 4))
                idx += 4
            }
            ATYP_IPV6 -> {
                if (length < idx + 16 + 2) return null
                addr = InetAddress.getByAddress(data.copyOfRange(idx, idx + 16))
                idx += 16
            }
            ATYP_DOMAIN -> {
                if (length < idx + 1) return null
                val dLen = data[idx].toInt() and 0xFF
                idx++
                if (length < idx + dLen + 2) return null
                domain = String(data, idx, dLen, Charsets.UTF_8)
                idx += dLen
            }
            else -> return null
        }
        val port = ((data[idx].toInt() and 0xFF) shl 8) or (data[idx + 1].toInt() and 0xFF)
        idx += 2
        val payload = data.copyOfRange(idx, length)
        return ParsedSocks5Udp(addr, domain, port, payload)
    }

    private fun buildSocks5UdpPacket(srcAddr: InetAddress, srcPort: Int, payload: ByteArray): ByteArray {
        val rawIp = srcAddr.address
        val atyp = if (srcAddr is Inet4Address || rawIp.size == 4) ATYP_IPV4 else ATYP_IPV6
        val baos = ByteArrayOutputStream(6 + rawIp.size + payload.size)
        baos.write(0x00)
        baos.write(0x00)
        baos.write(0x00)
        baos.write(atyp)
        baos.write(rawIp)
        baos.write((srcPort ushr 8) and 0xFF)
        baos.write(srcPort and 0xFF)
        baos.write(payload)
        return baos.toByteArray()
    }

    private fun readFully(input: InputStream, dest: ByteArray) {
        var offset = 0
        while (offset < dest.size) {
            val read = input.read(dest, offset, dest.size - offset)
            if (read < 0) throw EOFException("Unexpected EOF on SOCKS5 stream")
            offset += read
        }
    }
}
