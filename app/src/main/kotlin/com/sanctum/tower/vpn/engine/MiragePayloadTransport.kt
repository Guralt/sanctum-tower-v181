package com.sanctum.tower.vpn.engine

import android.util.Log
import com.jcraft.jsch.SocketFactory
import com.sanctum.tower.vpn.model.InjectionMode
import com.sanctum.tower.vpn.model.TunnelCoreConfig
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

class MiragePayloadTransport(
    private val config: TunnelCoreConfig,
    private val protectSocket: (Socket) -> Boolean
) : SocketFactory {

    companion object {
        private const val TAG = "MiragePayloadTransport"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val HANDSHAKE_READ_TIMEOUT_MS = 10_000
        private const val SPLIT_MARKER = "[split]"
        private const val DELAY_SPLIT_MARKER = "[delay_split]"
        private const val DEFAULT_USER_AGENT = "Mozilla/5.0 (Linux; Android 11) SanctumTower/1.88"
    }

    override fun createSocket(host: String, port: Int): Socket {
        val rawSocket = Socket()
        runCatching { rawSocket.bind(InetSocketAddress(0)) }
        protectSocket(rawSocket)
        rawSocket.tcpNoDelay = true

        val proxyEndpoint = parseHostPort(config.proxyTcpHostPort)
        val bugHostTrimmed = config.bugHost.trim()
        val effectiveMode = config.injectionMode

        val connectHost: String
        val connectPort: Int
        when {
            proxyEndpoint != null -> {
                connectHost = proxyEndpoint.first
                connectPort = proxyEndpoint.second
            }
            bugHostTrimmed.isNotEmpty() && effectiveMode != InjectionMode.DIRECT -> {
                connectHost = bugHostTrimmed
                connectPort = if (config.useTlsWrap) 443 else port
            }
            else -> {
                connectHost = host
                connectPort = port
            }
        }

        try {
            rawSocket.connect(InetSocketAddress(connectHost, connectPort), CONNECT_TIMEOUT_MS)
        } catch (t: Throwable) {
            runCatching { rawSocket.close() }
            throw t
        }

        val activeSocket: Socket = if (config.useTlsWrap) {
            val sniHost = bugHostTrimmed.ifEmpty { connectHost }
            val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val sslSocket = sslFactory.createSocket(rawSocket, sniHost, connectPort, true) as SSLSocket
            if (sniHost.isNotEmpty() && !isIpLiteral(sniHost)) {
                val params = sslSocket.sslParameters
                params.serverNames = listOf(SNIHostName(sniHost))
                sslSocket.sslParameters = params
            }
            sslSocket.soTimeout = CONNECT_TIMEOUT_MS
            sslSocket.startHandshake()
            sslSocket
        } else {
            rawSocket
        }

        val needsHttpHandshake = effectiveMode != InjectionMode.DIRECT || proxyEndpoint != null
        if (!needsHttpHandshake) {
            activeSocket.soTimeout = 0
            return activeSocket
        }

        try {
            performHttpUpgradeHandshake(activeSocket, host, port, proxyEndpoint != null)
            activeSocket.soTimeout = 0
            return activeSocket
        } catch (t: Throwable) {
            runCatching { activeSocket.close() }
            throw t
        }
    }

    override fun getInputStream(socket: Socket): InputStream = socket.getInputStream()

    override fun getOutputStream(socket: Socket): OutputStream = socket.getOutputStream()

    private fun performHttpUpgradeHandshake(
        socket: Socket,
        sshHost: String,
        sshPort: Int,
        viaProxy: Boolean
    ) {
        socket.soTimeout = HANDSHAKE_READ_TIMEOUT_MS
        val expanded = expandPayload(
            template = config.payload,
            sshHost = sshHost,
            sshPort = sshPort,
            bugHost = config.bugHost.trim(),
            injectionMode = config.injectionMode,
            viaProxy = viaProxy
        )

        val chunks = expanded
            .replace(DELAY_SPLIT_MARKER, SPLIT_MARKER)
            .split(SPLIT_MARKER)

        val out = socket.getOutputStream()
        for ((idx, chunk) in chunks.withIndex()) {
            if (chunk.isNotEmpty()) {
                out.write(chunk.toByteArray(Charsets.ISO_8859_1))
                out.flush()
            }
            if (idx < chunks.lastIndex) {
                Thread.sleep(40L)
            }
        }

        val statusAndHeaders = readHttpHeaderExact(socket.getInputStream())
        val firstLine = statusAndHeaders.lineSequence().firstOrNull()?.trim().orEmpty()
        val statusCode = firstLine.split(' ').getOrNull(1)?.toIntOrNull()
        if (statusCode != 101 && statusCode != 200) {
            throw IOException("HTTP pre-handshake rejected: ${firstLine.ifBlank { "empty response" }}")
        }
        Log.d(TAG, "HTTP upgrade handshake succeeded: $firstLine")
    }

    /**
     * Reads byte-by-byte until CRLFCRLF so zero post-header SSH banner bytes are consumed into any buffer.
     */
    private fun readHttpHeaderExact(input: InputStream): String {
        val baos = ByteArrayOutputStream(512)
        var state = 0
        var total = 0
        while (total < 16_384) {
            val b = input.read()
            if (b == -1) {
                throw IOException("Unexpected EOF during HTTP pre-handshake")
            }
            baos.write(b)
            total++
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (state == 4) break
        }
        if (state != 4) {
            throw IOException("Malformed HTTP header (>16 KB) during pre-handshake")
        }
        return baos.toString(Charsets.ISO_8859_1.name())
    }

    internal fun expandPayload(
        template: String,
        sshHost: String,
        sshPort: Int,
        bugHost: String,
        injectionMode: InjectionMode,
        viaProxy: Boolean
    ): String {
        val rawTemplate = template.ifBlank {
            when {
                injectionMode == InjectionMode.WEBSOCKET -> TunnelCoreConfig.DEFAULT_WEBSOCKET_PAYLOAD
                viaProxy -> "CONNECT [host_port] HTTP/1.1[crlf]Host: [host][crlf][crlf]"
                else -> "GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf][crlf]"
            }
        }
        val effectiveHostHeader = bugHost.ifEmpty { sshHost }
        return rawTemplate
            .replace("[host_port]", "$sshHost:$sshPort")
            .replace("[host]", effectiveHostHeader)
            .replace("[ssh_host]", sshHost)
            .replace("[port]", sshPort.toString())
            .replace("[protocol]", "HTTP/1.1")
            .replace("[method]", if (viaProxy && injectionMode != InjectionMode.WEBSOCKET) "CONNECT" else "GET")
            .replace("[crlf]", "\r\n")
            .replace("[lfcr]", "\n\r")
            .replace("[lf]", "\n")
            .replace("[cr]", "\r")
            .replace("[ua]", DEFAULT_USER_AGENT)
    }

    private fun parseHostPort(raw: String): Pair<String, Int>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val host: String
        val port: Int
        if (trimmed.startsWith("[")) {
            val closeIdx = trimmed.indexOf(']')
            if (closeIdx <= 1) return null
            host = trimmed.substring(1, closeIdx)
            val rest = trimmed.substring(closeIdx + 1)
            port = if (rest.startsWith(":")) {
                rest.substring(1).toIntOrNull() ?: return null
            } else {
                80
            }
        } else {
            val colonIdx = trimmed.lastIndexOf(':')
            if (colonIdx > 0) {
                host = trimmed.substring(0, colonIdx).trim()
                port = trimmed.substring(colonIdx + 1).trim().toIntOrNull() ?: return null
            } else {
                host = trimmed
                port = 80
            }
        }
        if (host.isBlank() || port !in 1..65535) return null
        return host to port
    }

    private fun isIpLiteral(host: String): Boolean =
        host.all { it.isDigit() || it == '.' || it == ':' }
}
