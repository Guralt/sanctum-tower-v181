package com.sanctum.tower.shizuku.adb

import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.SSLSocket

private const val TAG = "AdbPairClient"
private const val CURRENT_KEY_HEADER_VERSION = 1.toByte()
private const val MIN_SUPPORTED_KEY_HEADER_VERSION = 1.toByte()
private const val MAX_SUPPORTED_KEY_HEADER_VERSION = 1.toByte()
private const val MAX_PEER_INFO_SIZE = 8192
private const val MAX_PAYLOAD_SIZE = MAX_PEER_INFO_SIZE * 2
private const val EXPORTED_KEY_LABEL = "adb-label\u0000"
private const val EXPORTED_KEY_SIZE = 64
private const val PAIRING_PACKET_HEADER_SIZE = 6
private const val CONNECT_TIMEOUT_MS = 5000

private class PeerInfo(
    val type: Byte,
    data: ByteArray
) {
    val data = ByteArray(MAX_PEER_INFO_SIZE - 1)

    init {
        data.copyInto(this.data, 0, 0, data.size.coerceAtMost(MAX_PEER_INFO_SIZE - 1))
    }

    enum class Type(val value: Byte) {
        ADB_RSA_PUB_KEY(0.toByte()),
        ADB_DEVICE_GUID(0.toByte())
    }

    fun writeTo(buffer: ByteBuffer) {
        buffer.put(type)
        buffer.put(data)
    }

    companion object {
        fun readFrom(buffer: ByteBuffer): PeerInfo {
            val type = buffer.get()
            val data = ByteArray(MAX_PEER_INFO_SIZE - 1)
            buffer.get(data)
            return PeerInfo(type, data)
        }
    }
}

private class PairingPacketHeader(
    val version: Byte,
    val type: Byte,
    val payload: Int
) {
    enum class Type(val value: Byte) {
        SPAKE2_MSG(0.toByte()),
        PEER_INFO(1.toByte())
    }

    fun writeTo(buffer: ByteBuffer) {
        buffer.put(version)
        buffer.put(type)
        buffer.putInt(payload)
    }

    companion object {
        fun readFrom(buffer: ByteBuffer): PairingPacketHeader? {
            val version = buffer.get()
            val type = buffer.get()
            val payload = buffer.int
            if (version < MIN_SUPPORTED_KEY_HEADER_VERSION || version > MAX_SUPPORTED_KEY_HEADER_VERSION) {
                Log.e(TAG, "PairingPacketHeader version mismatch (them=$version)")
                return null
            }
            if (type != Type.SPAKE2_MSG.value && type != Type.PEER_INFO.value) {
                Log.e(TAG, "Unknown PairingPacket type=$type")
                return null
            }
            if (payload <= 0 || payload > MAX_PAYLOAD_SIZE) {
                Log.e(TAG, "Invalid payload size=$payload")
                return null
            }
            return PairingPacketHeader(version, type, payload)
        }
    }
}

/**
 * JNI wrapper for BoringSSL SPAKE2+ & AES-128-GCM inside {@code libadb.so}.
 * Class path and method signatures must stay matched with {@code adb_pairing.cpp} JNI_OnLoad.
 */
internal class PairingContext private constructor(private val nativePtr: Long) {

    val msg: ByteArray = nativeMsg(nativePtr)

    fun initCipher(theirMsg: ByteArray): Boolean = nativeInitCipher(nativePtr, theirMsg)
    fun encrypt(input: ByteArray): ByteArray? = nativeEncrypt(nativePtr, input)
    fun decrypt(input: ByteArray): ByteArray? = nativeDecrypt(nativePtr, input)
    fun destroy() = nativeDestroy(nativePtr)

    companion object {
        init {
            System.loadLibrary("adb")
        }

        fun create(password: ByteArray): PairingContext? {
            val ptr = nativeConstructor(true, password)
            return if (ptr != 0L) PairingContext(ptr) else null
        }

        @JvmStatic
        private external fun nativeConstructor(isClient: Boolean, password: ByteArray): Long

        @JvmStatic
        private external fun nativeMsg(ptr: Long): ByteArray

        @JvmStatic
        private external fun nativeInitCipher(ptr: Long, theirMsg: ByteArray): Boolean

        @JvmStatic
        private external fun nativeEncrypt(ptr: Long, input: ByteArray): ByteArray?

        @JvmStatic
        private external fun nativeDecrypt(ptr: Long, input: ByteArray): ByteArray?

        @JvmStatic
        private external fun nativeDestroy(ptr: Long)
    }
}

@RequiresApi(Build.VERSION_CODES.R)
class AdbPairingClient(
    private val host: String,
    private val port: Int,
    private val pairCode: String,
    private val key: AdbKey
) : Closeable {

    private enum class State {
        Ready,
        ExchangingMsgs,
        ExchangingPeerInfo,
        Stopped
    }

    private var socket: Socket? = null
    private var inputStream: DataInputStream? = null
    private var outputStream: DataOutputStream? = null
    private var pairingContext: PairingContext? = null

    private val peerInfo = PeerInfo(PeerInfo.Type.ADB_RSA_PUB_KEY.value, key.adbPublicKey)
    private var state = State.Ready

    fun start(): Boolean {
        setupTlsConnection()

        state = State.ExchangingMsgs
        if (!doExchangeMsgs()) {
            state = State.Stopped
            return false
        }

        state = State.ExchangingPeerInfo
        if (!doExchangePeerInfo()) {
            state = State.Stopped
            return false
        }

        state = State.Stopped
        return true
    }

    private fun setupTlsConnection() {
        val rawSocket = Socket()
        rawSocket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
        rawSocket.tcpNoDelay = true
        rawSocket.soTimeout = 10_000
        socket = rawSocket

        val sslContext = key.sslContext
        val sslSocket = sslContext.socketFactory.createSocket(rawSocket, host, port, true) as SSLSocket
        sslSocket.startHandshake()

        inputStream = DataInputStream(sslSocket.inputStream)
        outputStream = DataOutputStream(sslSocket.outputStream)

        val pairCodeBytes = pairCode.toByteArray()
        val keyMaterial = exportKeyingMaterial(sslSocket, EXPORTED_KEY_LABEL, null, EXPORTED_KEY_SIZE)
        val passwordBytes = ByteArray(pairCodeBytes.size + keyMaterial.size)
        pairCodeBytes.copyInto(passwordBytes)
        keyMaterial.copyInto(passwordBytes, pairCodeBytes.size)

        val ctx = PairingContext.create(passwordBytes)
            ?: throw IllegalStateException("Unable to initialize SPAKE2+ PairingContext.")
        pairingContext = ctx
    }

    private fun exportKeyingMaterial(
        sslSocket: SSLSocket,
        label: String,
        context: ByteArray?,
        length: Int
    ): ByteArray {
        val conscryptClass = Class.forName("com.android.org.conscrypt.Conscrypt")
        val method = conscryptClass.getMethod(
            "exportKeyingMaterial",
            SSLSocket::class.java,
            String::class.java,
            ByteArray::class.java,
            Int::class.javaPrimitiveType
        )
        return method.invoke(null, sslSocket, label, context, length) as ByteArray
    }

    private fun createHeader(type: PairingPacketHeader.Type, payloadSize: Int): PairingPacketHeader =
        PairingPacketHeader(CURRENT_KEY_HEADER_VERSION, type.value, payloadSize)

    private fun readHeader(): PairingPacketHeader? {
        val input = inputStream ?: return null
        val bytes = ByteArray(PAIRING_PACKET_HEADER_SIZE)
        input.readFully(bytes)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        return PairingPacketHeader.readFrom(buffer)
    }

    private fun writeHeader(header: PairingPacketHeader, payload: ByteArray) {
        val out = outputStream ?: throw IllegalStateException("OutputStream not initialized")
        val buffer = ByteBuffer.allocate(PAIRING_PACKET_HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)
        header.writeTo(buffer)
        out.write(buffer.array())
        out.write(payload)
        out.flush()
    }

    private fun doExchangeMsgs(): Boolean {
        val ctx = pairingContext ?: return false
        val input = inputStream ?: return false
        val msg = ctx.msg
        val ourHeader = createHeader(PairingPacketHeader.Type.SPAKE2_MSG, msg.size)
        writeHeader(ourHeader, msg)

        val theirHeader = readHeader() ?: return false
        if (theirHeader.type != PairingPacketHeader.Type.SPAKE2_MSG.value) return false
        val theirMessage = ByteArray(theirHeader.payload)
        input.readFully(theirMessage)

        return ctx.initCipher(theirMessage)
    }

    private fun doExchangePeerInfo(): Boolean {
        val ctx = pairingContext ?: return false
        val input = inputStream ?: return false
        val buf = ByteBuffer.allocate(MAX_PEER_INFO_SIZE).order(ByteOrder.BIG_ENDIAN)
        peerInfo.writeTo(buf)
        val outBuf = ctx.encrypt(buf.array()) ?: return false

        val ourHeader = createHeader(PairingPacketHeader.Type.PEER_INFO, outBuf.size)
        writeHeader(ourHeader, outBuf)

        val theirHeader = readHeader() ?: return false
        if (theirHeader.type != PairingPacketHeader.Type.PEER_INFO.value) return false
        val theirMessage = ByteArray(theirHeader.payload)
        input.readFully(theirMessage)

        val decrypted = ctx.decrypt(theirMessage) ?: throw AdbInvalidPairingCodeException()
        if (decrypted.size != MAX_PEER_INFO_SIZE) {
            Log.e(TAG, "Got PeerInfo size=${decrypted.size}, expected=$MAX_PEER_INFO_SIZE")
            return false
        }
        val theirPeerInfo = PeerInfo.readFrom(ByteBuffer.wrap(decrypted))
        Log.d(TAG, "Paired peer type=${theirPeerInfo.type}")
        return true
    }

    override fun close() {
        runCatching { inputStream?.close() }
        runCatching { outputStream?.close() }
        runCatching { socket?.close() }
        runCatching { pairingContext?.destroy() }
        pairingContext = null
    }
}
