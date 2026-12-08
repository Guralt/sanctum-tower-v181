package com.sanctum.tower.shizuku.adb

import android.os.Build
import android.util.Log
import com.sanctum.tower.shizuku.adb.AdbProtocol.ADB_AUTH_RSAPUBLICKEY
import com.sanctum.tower.shizuku.adb.AdbProtocol.ADB_AUTH_SIGNATURE
import com.sanctum.tower.shizuku.adb.AdbProtocol.ADB_AUTH_TOKEN
import com.sanctum.tower.shizuku.adb.AdbProtocol.A_AUTH
import com.sanctum.tower.shizuku.adb.AdbProtocol.A_CLSE
import com.sanctum.tower.shizuku.adb.AdbProtocol.A_CNXN
import com.sanctum.tower.shizuku.adb.AdbProtocol.A_MAXDATA
import com.sanctum.tower.shizuku.adb.AdbProtocol.A_OKAY
import com.sanctum.tower.shizuku.adb.AdbProtocol.A_OPEN
import com.sanctum.tower.shizuku.adb.AdbProtocol.A_STLS
import com.sanctum.tower.shizuku.adb.AdbProtocol.A_STLS_VERSION
import com.sanctum.tower.shizuku.adb.AdbProtocol.A_VERSION
import com.sanctum.tower.shizuku.adb.AdbProtocol.A_WRTE
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket

private const val TAG = "AdbClient"

class AdbClient(
    private val host: String,
    private val port: Int,
    private val key: AdbKey
) : Closeable {

    private var socket: Socket? = null
    private var plainInputStream: DataInputStream? = null
    private var plainOutputStream: DataOutputStream? = null

    private var useTls = false
    private var tlsSocket: SSLSocket? = null
    private var tlsInputStream: DataInputStream? = null
    private var tlsOutputStream: DataOutputStream? = null

    private val inputStream: DataInputStream
        get() = (if (useTls) tlsInputStream else plainInputStream)
            ?: throw IllegalStateException("ADB inputStream not connected")

    private val outputStream: DataOutputStream
        get() = (if (useTls) tlsOutputStream else plainOutputStream)
            ?: throw IllegalStateException("ADB outputStream not connected")

    fun connect() {
        val rawSocket = Socket()
        rawSocket.connect(InetSocketAddress(host, port), 5000)
        rawSocket.tcpNoDelay = true
        rawSocket.soTimeout = 15_000
        socket = rawSocket

        plainInputStream = DataInputStream(rawSocket.getInputStream())
        plainOutputStream = DataOutputStream(rawSocket.getOutputStream())

        write(A_CNXN, A_VERSION, A_MAXDATA, "host::")
        var message = read()

        if (message.command == A_STLS) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                error("Connect to adb with TLS is not supported before Android 10")
            }
            write(A_STLS, A_STLS_VERSION, 0)
            val sslContext = key.sslContext
            val ssl = sslContext.socketFactory.createSocket(rawSocket, host, port, true) as SSLSocket
            try {
                ssl.startHandshake()
            } catch (e: SSLException) {
                throw AdbPairingRequiredException(e.message, e)
            }
            Log.d(TAG, "ADB TLS handshake succeeded.")
            tlsSocket = ssl
            tlsInputStream = DataInputStream(ssl.inputStream)
            tlsOutputStream = DataOutputStream(ssl.outputStream)
            useTls = true
            message = read()
        } else if (message.command == A_AUTH) {
            if (message.arg0 != ADB_AUTH_TOKEN) {
                error("Expected ADB_AUTH_TOKEN, got ${message.arg0}")
            }
            write(A_AUTH, ADB_AUTH_SIGNATURE, 0, key.sign(message.data))
            message = read()
            if (message.command != A_CNXN) {
                write(A_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, key.adbPublicKey)
                message = read()
            }
        }

        if (message.command != A_CNXN) {
            throw AdbException("Expected A_CNXN after ADB auth, got ${message.toStringShort()}")
        }
    }

    fun command(cmd: String, listener: ((ByteArray) -> Unit)? = null) {
        val localId = 1
        write(A_OPEN, localId, 0, cmd)
        var message = read()
        when (message.command) {
            A_OKAY -> {
                while (true) {
                    message = read()
                    val remoteId = message.arg0
                    if (message.command == A_WRTE) {
                        val payload = message.data
                        if (message.dataLength > 0 && payload != null) {
                            listener?.invoke(payload)
                        }
                        write(A_OKAY, localId, remoteId)
                    } else if (message.command == A_CLSE) {
                        write(A_CLSE, localId, remoteId)
                        break
                    } else {
                        throw AdbException("Unexpected command during ADB shell stream: ${message.toStringShort()}")
                    }
                }
            }
            A_CLSE -> {
                val remoteId = message.arg0
                write(A_CLSE, localId, remoteId)
            }
            else -> {
                throw AdbException("Expected A_OKAY or A_CLSE, got ${message.toStringShort()}")
            }
        }
    }

    private fun write(command: Int, arg0: Int, arg1: Int, data: ByteArray? = null) =
        write(AdbMessage(command, arg0, arg1, data))

    private fun write(command: Int, arg0: Int, arg1: Int, data: String) =
        write(AdbMessage(command, arg0, arg1, data))

    private fun write(message: AdbMessage) {
        outputStream.write(message.toByteArray())
        outputStream.flush()
    }

    private fun read(): AdbMessage {
        val header = ByteBuffer.allocate(AdbMessage.HEADER_LENGTH).order(ByteOrder.LITTLE_ENDIAN)
        inputStream.readFully(header.array(), 0, AdbMessage.HEADER_LENGTH)
        val command = header.int
        val arg0 = header.int
        val arg1 = header.int
        val dataLength = header.int
        val checksum = header.int
        val magic = header.int
        val data = if (dataLength > 0) {
            ByteArray(dataLength).also { inputStream.readFully(it, 0, dataLength) }
        } else if (dataLength == 0) {
            null
        } else {
            throw AdbException("Negative ADB payload length: $dataLength")
        }
        val msg = AdbMessage(command, arg0, arg1, dataLength, checksum, magic, data)
        msg.validateOrThrow()
        return msg
    }

    override fun close() {
        runCatching { plainInputStream?.close() }
        runCatching { plainOutputStream?.close() }
        runCatching { socket?.close() }
        if (useTls) {
            runCatching { tlsInputStream?.close() }
            runCatching { tlsOutputStream?.close() }
            runCatching { tlsSocket?.close() }
        }
    }
}
