package com.sanctum.tower.transfer.network

import android.os.SystemClock
import com.sanctum.tower.transfer.crypto.TransferIdentityManager
import com.sanctum.tower.transfer.model.FileDto
import com.sanctum.tower.transfer.model.FileTransferProgress
import com.sanctum.tower.transfer.model.FileTransferStatus
import com.sanctum.tower.transfer.model.IncomingTransferPrompt
import com.sanctum.tower.transfer.model.InfoResponseDtoV2
import com.sanctum.tower.transfer.model.PrepareUploadRequestDto
import com.sanctum.tower.transfer.model.PrepareUploadResponseDto
import com.sanctum.tower.transfer.model.RegisterDtoV2
import com.sanctum.tower.transfer.model.RegisterResponseDtoV2
import com.sanctum.tower.transfer.model.TransferProtocol
import com.sanctum.tower.transfer.storage.IncomingFileSink
import com.sanctum.tower.transfer.storage.TransferMediaStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.BindException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

class TransferHttpsServer(
    private val identityManager: TransferIdentityManager,
    private val mediaStore: TransferMediaStore,
    private val localInfoProvider: () -> RegisterDtoV2,
    private val isQuickSaveEnabled: () -> Boolean,
    private val callbacks: Callbacks
) {

    interface Callbacks {
        fun onPeerRegistered(dto: RegisterDtoV2, ip: String)
        fun onIncomingApprovalNeeded(prompt: IncomingTransferPrompt)
        fun onIncomingSessionStarted(sessionId: String, senderAlias: String, senderFingerprint: String, files: List<FileTransferProgress>)
        fun onIncomingFileProgress(sessionId: String, progress: FileTransferProgress)
        fun onIncomingSessionFinished(sessionId: String, cancelledBySender: Boolean, reason: String?)
    }

    private enum class SessionState {
        PENDING_APPROVAL,
        RECEIVING,
        COMPLETED,
        CANCELLED
    }

    private class IncomingSession(
        val sessionId: String,
        val senderAlias: String,
        val senderFingerprint: String,
        val senderIp: String,
        val files: Map<String, FileDto>,
        @Volatile var state: SessionState,
        val approvalDeferred: CompletableDeferred<Boolean> = CompletableDeferred(),
        val tokens: ConcurrentHashMap<String, String> = ConcurrentHashMap(),
        val activeFileIds: MutableSet<String> = ConcurrentHashMap.newKeySet(),
        val finishedFileIds: MutableSet<String> = ConcurrentHashMap.newKeySet(),
        val activeSinks: ConcurrentHashMap<String, IncomingFileSink> = ConcurrentHashMap(),
        val activeUploadSockets: ConcurrentHashMap<String, Socket> = ConcurrentHashMap(),
        val cancelledFlag: AtomicBoolean = AtomicBoolean(false)
    )

    private val running = AtomicBoolean(false)
    private val sessionLock = Any()

    @Volatile
    private var serverSocket: SSLServerSocket? = null

    @Volatile
    private var acceptThread: Thread? = null

    @Volatile
    private var workerPool: ExecutorService? = null

    @Volatile
    private var currentSession: IncomingSession? = null

    private val openSockets = ConcurrentHashMap.newKeySet<Socket>()
    private val random = SecureRandom()

    var boundPort: Int = TransferProtocol.DEFAULT_PORT
        private set

    fun start(): Int {
        if (running.get() && serverSocket?.isClosed == false) {
            return boundPort
        }
        val sslContext = identityManager.createServerSslContext()
        val factory = sslContext.serverSocketFactory
        val socket = try {
            (factory.createServerSocket() as SSLServerSocket).apply {
                reuseAddress = true
                wantClientAuth = true
                bind(InetSocketAddress(TransferProtocol.DEFAULT_PORT))
            }
        } catch (_: BindException) {
            (factory.createServerSocket() as SSLServerSocket).apply {
                reuseAddress = true
                wantClientAuth = true
                bind(InetSocketAddress(0))
            }
        }

        boundPort = socket.localPort
        serverSocket = socket
        running.set(true)
        val pool = Executors.newCachedThreadPool()
        workerPool = pool

        acceptThread = Thread({
            while (running.get() && !socket.isClosed) {
                try {
                    val client = socket.accept() as SSLSocket
                    openSockets.add(client)
                    pool.execute {
                        try {
                            handleClient(client)
                        } finally {
                            openSockets.remove(client)
                            runCatching { client.close() }
                        }
                    }
                } catch (_: IOException) {
                    if (!running.get()) break
                }
            }
        }, "NeuralTransferHttpsAccept").apply {
            isDaemon = true
            start()
        }
        return boundPort
    }

    fun respondToApproval(sessionId: String, accepted: Boolean) {
        val session = synchronized(sessionLock) {
            currentSession?.takeIf { it.sessionId == sessionId }
        } ?: return
        session.approvalDeferred.complete(accepted)
    }

    fun cancelActiveIncoming(reason: String) {
        val session = synchronized(sessionLock) {
            val s = currentSession
            if (s != null) {
                currentSession = null
            }
            s
        } ?: return
        abortSession(session, cancelledBySender = false, reason = reason)
    }

    fun stop(reason: String = "Server stopped") {
        running.set(false)
        val session = synchronized(sessionLock) {
            val s = currentSession
            currentSession = null
            s
        }
        if (session != null) {
            abortSession(session, cancelledBySender = false, reason = reason)
        }
        runCatching { serverSocket?.close() }
        serverSocket = null
        openSockets.forEach { sock ->
            runCatching { sock.close() }
        }
        openSockets.clear()
        workerPool?.shutdownNow()
        workerPool = null
        acceptThread = null
    }

    private fun abortSession(session: IncomingSession, cancelledBySender: Boolean, reason: String) {
        session.cancelledFlag.set(true)
        session.state = SessionState.CANCELLED
        session.approvalDeferred.complete(false)
        session.activeUploadSockets.values.forEach { sock ->
            runCatching { sock.close() }
        }
        session.activeUploadSockets.clear()
        session.activeSinks.values.forEach { sink ->
            runCatching { sink.abort() }
        }
        session.activeSinks.clear()
        callbacks.onIncomingSessionFinished(
            sessionId = session.sessionId,
            cancelledBySender = cancelledBySender,
            reason = reason
        )
    }

    private fun handleClient(socket: SSLSocket) {
        socket.soTimeout = HEADER_READ_TIMEOUT_MS
        try {
            socket.startHandshake()
        } catch (_: Throwable) {
            return
        }

        val peerIp = normalizeIp(socket.inetAddress)
        val peerCert = runCatching {
            socket.session.peerCertificates?.firstOrNull() as? X509Certificate
        }.getOrNull()
        val peerFingerprint = peerCert?.let { TransferIdentityManager.sha256Hex(it.encoded) }

        val input = BufferedInputStream(socket.inputStream, 16 * 1024)
        val output = socket.outputStream

        val requestLine = readAsciiLine(input, MAX_HEADER_LINE_BYTES) ?: return
        val parts = requestLine.trim().split(' ')
        if (parts.size < 3) {
            writeJsonResponse(output, 400, "Bad Request", """{"message":"Invalid HTTP request line"}""")
            return
        }
        val method = parts[0].uppercase(Locale.ROOT)
        val target = parts[1]
        val qIdx = target.indexOf('?')
        val path = if (qIdx >= 0) target.substring(0, qIdx) else target
        val query = if (qIdx >= 0) parseQuery(target.substring(qIdx + 1)) else emptyMap()

        val headers = HashMap<String, String>()
        var headerCount = 0
        while (true) {
            val line = readAsciiLine(input, MAX_HEADER_LINE_BYTES) ?: return
            if (line.isEmpty()) break
            headerCount++
            if (headerCount > 128) {
                writeJsonResponse(output, 400, "Bad Request", """{"message":"Too many headers"}""")
                return
            }
            val colon = line.indexOf(':')
            if (colon > 0) {
                val name = line.substring(0, colon).trim().lowercase(Locale.ROOT)
                val value = line.substring(colon + 1).trim()
                headers[name] = value
            }
        }

        if (headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
            output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
            output.flush()
        }

        val isChunked = headers["transfer-encoding"]
            ?.lowercase(Locale.ROOT)
            ?.contains("chunked") == true
        val contentLength = headers["content-length"]?.toLongOrNull()

        when (path) {
            TransferProtocol.PATH_INFO -> {
                if (method != "GET") {
                    writeJsonResponse(output, 405, "Method Not Allowed", """{"message":"Method not allowed"}""")
                    return
                }
                val local = localInfoProvider()
                val dto = InfoResponseDtoV2(
                    alias = local.alias,
                    version = local.version,
                    deviceModel = local.deviceModel,
                    deviceType = local.deviceType,
                    fingerprint = local.fingerprint,
                    download = false
                )
                writeJsonResponse(output, 200, "OK", dto.toJson().toString())
            }

            TransferProtocol.PATH_REGISTER -> {
                if (method != "POST") {
                    writeJsonResponse(output, 405, "Method Not Allowed", """{"message":"Method not allowed"}""")
                    return
                }
                val body = readSmallJsonBody(input, isChunked, contentLength)
                if (body == null) {
                    writeJsonResponse(output, 400, "Bad Request", """{"message":"Invalid body"}""")
                    return
                }
                val dto = runCatching { RegisterDtoV2.fromJson(JSONObject(body)) }.getOrNull()
                if (dto == null) {
                    writeJsonResponse(output, 400, "Bad Request", """{"message":"Invalid RegisterDto"}""")
                    return
                }
                callbacks.onPeerRegistered(dto, peerIp)
                val local = localInfoProvider()
                val response = RegisterResponseDtoV2(
                    alias = local.alias,
                    version = local.version,
                    deviceModel = local.deviceModel,
                    deviceType = local.deviceType,
                    fingerprint = local.fingerprint,
                    download = false
                )
                writeJsonResponse(output, 200, "OK", response.toJson().toString())
            }

            TransferProtocol.PATH_PREPARE_UPLOAD -> {
                if (method != "POST") {
                    writeJsonResponse(output, 405, "Method Not Allowed", """{"message":"Method not allowed"}""")
                    return
                }
                val body = readSmallJsonBody(input, isChunked, contentLength)
                if (body == null) {
                    writeJsonResponse(output, 400, "Bad Request", """{"message":"Invalid body"}""")
                    return
                }
                val request = runCatching { PrepareUploadRequestDto.fromJson(JSONObject(body)) }.getOrNull()
                if (request == null || request.files.isEmpty()) {
                    writeJsonResponse(output, 400, "Bad Request", """{"message":"Invalid prepare-upload payload"}""")
                    return
                }
                if (peerFingerprint == null || !peerFingerprint.equals(request.info.fingerprint, ignoreCase = true)) {
                    writeJsonResponse(
                        output,
                        403,
                        "Forbidden",
                        """{"message":"Client certificate fingerprint mismatch"}"""
                    )
                    return
                }
                callbacks.onPeerRegistered(request.info, peerIp)

                val session = synchronized(sessionLock) {
                    val existing = currentSession
                    if (existing != null &&
                        (existing.state == SessionState.PENDING_APPROVAL || existing.state == SessionState.RECEIVING)
                    ) {
                        null
                    } else {
                        IncomingSession(
                            sessionId = UUID.randomUUID().toString(),
                            senderAlias = request.info.alias,
                            senderFingerprint = peerFingerprint,
                            senderIp = peerIp,
                            files = request.files,
                            state = SessionState.PENDING_APPROVAL
                        ).also { currentSession = it }
                    }
                }

                if (session == null) {
                    writeJsonResponse(
                        output,
                        409,
                        "Conflict",
                        """{"message":"Blocked by another active session"}"""
                    )
                    return
                }

                val accepted = if (isQuickSaveEnabled()) {
                    true
                } else {
                    val fileList = request.files.values.toList()
                    val prompt = IncomingTransferPrompt(
                        sessionId = session.sessionId,
                        senderAlias = request.info.alias,
                        senderModel = request.info.deviceModel,
                        senderIp = peerIp,
                        senderFingerprint = peerFingerprint,
                        files = fileList,
                        totalBytes = fileList.sumOf { it.size }
                    )
                    callbacks.onIncomingApprovalNeeded(prompt)
                    runBlocking {
                        withTimeoutOrNull(APPROVAL_TIMEOUT_MS) {
                            session.approvalDeferred.await()
                        } ?: false
                    }
                }

                if (!accepted || session.cancelledFlag.get() || !running.get()) {
                    synchronized(sessionLock) {
                        if (currentSession?.sessionId == session.sessionId) {
                            currentSession = null
                        }
                    }
                    session.state = SessionState.CANCELLED
                    writeJsonResponse(output, 403, "Forbidden", """{"message":"Transfer declined"}""")
                    return
                }

                val tokens = LinkedHashMap<String, String>(request.files.size)
                val initialProgress = ArrayList<FileTransferProgress>(request.files.size)
                request.files.values.forEach { fileDto ->
                    val token = generateSecureToken()
                    tokens[fileDto.id] = token
                    session.tokens[fileDto.id] = token
                    initialProgress.add(
                        FileTransferProgress(
                            fileId = fileDto.id,
                            fileName = fileDto.fileName,
                            mimeType = fileDto.fileType,
                            totalBytes = fileDto.size,
                            transferredBytes = 0L,
                            status = FileTransferStatus.QUEUED
                        )
                    )
                }
                session.state = SessionState.RECEIVING
                callbacks.onIncomingSessionStarted(
                    sessionId = session.sessionId,
                    senderAlias = session.senderAlias,
                    senderFingerprint = session.senderFingerprint,
                    files = initialProgress
                )

                val respJson = PrepareUploadResponseDto(
                    sessionId = session.sessionId,
                    files = tokens
                ).toJson()
                writeJsonResponse(output, 200, "OK", respJson.toString())
            }

            TransferProtocol.PATH_UPLOAD -> {
                if (method != "POST") {
                    writeJsonResponse(output, 405, "Method Not Allowed", """{"message":"Method not allowed"}""")
                    return
                }
                val sessionId = query["sessionId"]?.takeIf { it.isNotBlank() }
                val fileId = query["fileId"]?.takeIf { it.isNotBlank() }
                val token = query["token"]?.takeIf { it.isNotBlank() }
                if (sessionId == null || fileId == null || token == null) {
                    writeJsonResponse(output, 400, "Bad Request", """{"message":"Missing sessionId, fileId, or token"}""")
                    return
                }

                val session = synchronized(sessionLock) { currentSession }
                if (session == null || session.state != SessionState.RECEIVING || session.cancelledFlag.get()) {
                    writeJsonResponse(output, 403, "Forbidden", """{"message":"No active upload session"}""")
                    return
                }
                if (session.sessionId != sessionId) {
                    writeJsonResponse(output, 409, "Conflict", """{"message":"Blocked by another active session"}""")
                    return
                }
                if (peerIp != session.senderIp ||
                    peerFingerprint == null ||
                    !peerFingerprint.equals(session.senderFingerprint, ignoreCase = true) ||
                    session.tokens[fileId] != token
                ) {
                    writeJsonResponse(output, 403, "Forbidden", """{"message":"Invalid token, IP, or fingerprint"}""")
                    return
                }
                val fileDto = session.files[fileId]
                if (fileDto == null) {
                    writeJsonResponse(output, 403, "Forbidden", """{"message":"Unknown fileId"}""")
                    return
                }
                if (!session.activeFileIds.add(fileId)) {
                    writeJsonResponse(output, 409, "Conflict", """{"message":"File upload already in progress"}""")
                    return
                }

                socket.soTimeout = UPLOAD_READ_TIMEOUT_MS
                handleFileUpload(socket, input, output, session, fileDto, isChunked, contentLength)
            }

            TransferProtocol.PATH_CANCEL -> {
                if (method != "POST") {
                    writeJsonResponse(output, 405, "Method Not Allowed", """{"message":"Method not allowed"}""")
                    return
                }
                val sessionId = query["sessionId"]?.takeIf { it.isNotBlank() }
                if (sessionId == null) {
                    writeJsonResponse(output, 400, "Bad Request", """{"message":"Missing sessionId"}""")
                    return
                }
                val matching = synchronized(sessionLock) {
                    val s = currentSession
                    if (s != null && s.sessionId == sessionId) {
                        if (peerIp != s.senderIp ||
                            peerFingerprint == null ||
                            !peerFingerprint.equals(s.senderFingerprint, ignoreCase = true)
                        ) {
                            return@synchronized Pair(s, false)
                        }
                        currentSession = null
                        Pair(s, true)
                    } else {
                        null
                    }
                }
                if (matching != null && !matching.second) {
                    writeJsonResponse(output, 403, "Forbidden", """{"message":"Unauthorized cancel"}""")
                    return
                }
                if (matching != null) {
                    abortSession(matching.first, cancelledBySender = true, reason = "Transfer cancelled by sender")
                }
                writeJsonResponse(output, 200, "OK", "{}")
            }

            else -> {
                writeJsonResponse(output, 404, "Not Found", """{"message":"Not found"}""")
            }
        }
    }

    private fun handleFileUpload(
        socket: Socket,
        input: InputStream,
        output: OutputStream,
        session: IncomingSession,
        fileDto: FileDto,
        isChunked: Boolean,
        contentLength: Long?
    ) {
        if (!isChunked && contentLength == null) {
            session.activeFileIds.remove(fileDto.id)
            writeJsonResponse(output, 400, "Bad Request", """{"message":"Missing Content-Length"}""")
            return
        }

        var sink: IncomingFileSink? = null
        try {
            val openedSink = mediaStore.openIncomingTarget(fileDto.fileName, fileDto.fileType)
            sink = openedSink
            session.activeSinks[fileDto.id] = openedSink
            session.activeUploadSockets[fileDto.id] = socket

            val digest = MessageDigest.getInstance("SHA-256")
            var received = 0L
            var lastReportMs = 0L

            fun reportProgress(status: FileTransferStatus, error: String? = null) {
                callbacks.onIncomingFileProgress(
                    session.sessionId,
                    FileTransferProgress(
                        fileId = fileDto.id,
                        fileName = fileDto.fileName,
                        mimeType = fileDto.fileType,
                        totalBytes = fileDto.size,
                        transferredBytes = received,
                        status = status,
                        errorMessage = error
                    )
                )
            }

            reportProgress(FileTransferStatus.TRANSFERRING)

            val buffer = ByteArray(64 * 1024)
            if (isChunked) {
                streamChunked(input) { chunkData, count ->
                    if (session.cancelledFlag.get() || !running.get()) {
                        throw IOException("Transfer cancelled")
                    }
                    openedSink.outputStream.write(chunkData, 0, count)
                    digest.update(chunkData, 0, count)
                    received += count
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastReportMs >= 90L) {
                        lastReportMs = now
                        reportProgress(FileTransferStatus.TRANSFERRING)
                    }
                }
            } else {
                var remaining = contentLength ?: 0L
                while (remaining > 0L) {
                    if (session.cancelledFlag.get() || !running.get()) {
                        throw IOException("Transfer cancelled")
                    }
                    val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                    val read = input.read(buffer, 0, toRead)
                    if (read < 0) throw EOFException("Unexpected end of stream")
                    if (read == 0) continue
                    openedSink.outputStream.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    received += read
                    remaining -= read
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastReportMs >= 90L) {
                        lastReportMs = now
                        reportProgress(FileTransferStatus.TRANSFERRING)
                    }
                }
            }

            val expectedSha = fileDto.sha256
            if (!expectedSha.isNullOrBlank()) {
                val actualSha = TransferIdentityManager.sha256Hex(digest.digest())
                if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                    openedSink.abort()
                    reportProgress(FileTransferStatus.FAILED, "Checksum mismatch")
                    writeJsonResponse(output, 422, "Unprocessable Entity", """{"message":"Checksum mismatch"}""")
                    return
                }
            }

            openedSink.commit()
            reportProgress(FileTransferStatus.COMPLETED)
            writeJsonResponse(output, 200, "OK", "{}")
        } catch (t: Throwable) {
            runCatching { sink?.abort() }
            val cancelled = session.cancelledFlag.get()
            callbacks.onIncomingFileProgress(
                session.sessionId,
                FileTransferProgress(
                    fileId = fileDto.id,
                    fileName = fileDto.fileName,
                    mimeType = fileDto.fileType,
                    totalBytes = fileDto.size,
                    transferredBytes = 0L,
                    status = if (cancelled) FileTransferStatus.CANCELLED else FileTransferStatus.FAILED,
                    errorMessage = if (cancelled) "Transfer cancelled" else (t.message ?: "Upload failed")
                )
            )
            if (!cancelled) {
                runCatching {
                    writeJsonResponse(output, 500, "Internal Server Error", """{"message":"Upload failed"}""")
                }
            }
        } finally {
            session.activeSinks.remove(fileDto.id)
            session.activeUploadSockets.remove(fileDto.id)
            session.activeFileIds.remove(fileDto.id)
            session.finishedFileIds.add(fileDto.id)
            if (session.finishedFileIds.size >= session.files.size && !session.cancelledFlag.get()) {
                val completed = synchronized(sessionLock) {
                    if (currentSession?.sessionId == session.sessionId) {
                        session.state = SessionState.COMPLETED
                        currentSession = null
                        true
                    } else {
                        false
                    }
                }
                if (completed) {
                    callbacks.onIncomingSessionFinished(
                        sessionId = session.sessionId,
                        cancelledBySender = false,
                        reason = null
                    )
                }
            }
        }
    }

    private fun readSmallJsonBody(input: InputStream, isChunked: Boolean, contentLength: Long?): String? {
        val baos = ByteArrayOutputStream()
        return try {
            if (isChunked) {
                var total = 0
                streamChunked(input) { data, count ->
                    total += count
                    if (total > MAX_JSON_BODY_BYTES) throw IOException("JSON body too large")
                    baos.write(data, 0, count)
                }
            } else {
                val len = contentLength ?: 0L
                if (len < 0L || len > MAX_JSON_BODY_BYTES) return null
                val buf = ByteArray(8192)
                var remaining = len
                while (remaining > 0L) {
                    val read = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                    if (read < 0) return null
                    baos.write(buf, 0, read)
                    remaining -= read
                }
            }
            String(baos.toByteArray(), StandardCharsets.UTF_8)
        } catch (_: Throwable) {
            null
        }
    }

    private inline fun streamChunked(input: InputStream, onBytes: (ByteArray, Int) -> Unit) {
        val buf = ByteArray(64 * 1024)
        while (true) {
            val sizeLine = readAsciiLine(input, MAX_HEADER_LINE_BYTES)
                ?: throw EOFException("Unexpected EOF in chunked header")
            val semi = sizeLine.indexOf(';')
            val hex = (if (semi >= 0) sizeLine.substring(0, semi) else sizeLine).trim()
            val chunkSize = hex.toLongOrNull(16) ?: throw IOException("Malformed chunk size: $hex")
            if (chunkSize == 0L) {
                while (true) {
                    val trailer = readAsciiLine(input, MAX_HEADER_LINE_BYTES) ?: break
                    if (trailer.isEmpty()) break
                }
                return
            }
            var remaining = chunkSize
            while (remaining > 0L) {
                val toRead = minOf(buf.size.toLong(), remaining).toInt()
                val read = input.read(buf, 0, toRead)
                if (read < 0) throw EOFException("Unexpected EOF inside chunk")
                if (read > 0) {
                    onBytes(buf, read)
                    remaining -= read
                }
            }
            val cr = input.read()
            val lf = if (cr == '\r'.code) input.read() else cr
            if (lf != '\n'.code) throw IOException("Missing CRLF after chunk payload")
        }
    }

    private fun readAsciiLine(input: InputStream, maxLength: Int): String? {
        val baos = ByteArrayOutputStream(128)
        var b = input.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (baos.size() >= maxLength) throw IOException("HTTP line too long")
            if (b != '\r'.code) {
                baos.write(b)
            }
            b = input.read()
        }
        return String(baos.toByteArray(), StandardCharsets.US_ASCII)
    }

    private fun writeJsonResponse(output: OutputStream, status: Int, reason: String, json: String) {
        val bodyBytes = json.toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.US_ASCII))
        output.write(bodyBytes)
        output.flush()
    }

    private fun parseQuery(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val result = HashMap<String, String>()
        rawQuery.split('&').forEach { pair ->
            if (pair.isEmpty()) return@forEach
            val eq = pair.indexOf('=')
            val key = if (eq >= 0) pair.substring(0, eq) else pair
            val value = if (eq >= 0) pair.substring(eq + 1) else ""
            runCatching {
                val decodedKey = URLDecoder.decode(key, "UTF-8")
                val decodedVal = URLDecoder.decode(value, "UTF-8")
                result[decodedKey] = decodedVal
            }
        }
        return result
    }

    private fun generateSecureToken(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        val sb = StringBuilder(32)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(TOKEN_HEX[v ushr 4])
            sb.append(TOKEN_HEX[v and 0x0F])
        }
        return sb.toString()
    }

    companion object {
        private const val HEADER_READ_TIMEOUT_MS = 30_000
        private const val UPLOAD_READ_TIMEOUT_MS = 90_000
        private const val APPROVAL_TIMEOUT_MS = 65_000L
        private const val MAX_HEADER_LINE_BYTES = 16 * 1024
        private const val MAX_JSON_BODY_BYTES = 2 * 1024 * 1024
        private val TOKEN_HEX = "0123456789abcdef".toCharArray()

        fun normalizeIp(address: InetAddress?): String {
            if (address == null) return ""
            if (address is Inet4Address) {
                return address.hostAddress ?: ""
            }
            if (address is Inet6Address) {
                val raw = address.hostAddress ?: ""
                val noScope = raw.substringBefore('%')
                return if (noScope.startsWith("::ffff:", ignoreCase = true)) {
                    noScope.substring(7)
                } else {
                    noScope
                }
            }
            return address.hostAddress?.substringBefore('%') ?: ""
        }
    }
}
