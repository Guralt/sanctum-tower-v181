package com.sanctum.tower.transfer.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.SystemClock
import com.sanctum.tower.transfer.crypto.TransferIdentityManager
import com.sanctum.tower.transfer.model.DiscoveredDevice
import com.sanctum.tower.transfer.model.FileDto
import com.sanctum.tower.transfer.model.FileTransferProgress
import com.sanctum.tower.transfer.model.FileTransferStatus
import com.sanctum.tower.transfer.model.PickedFileItem
import com.sanctum.tower.transfer.model.PrepareUploadRequestDto
import com.sanctum.tower.transfer.model.PrepareUploadResponseDto
import com.sanctum.tower.transfer.model.RegisterDtoV2
import com.sanctum.tower.transfer.model.TransferProtocol
import com.sanctum.tower.transfer.storage.TransferMediaStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.util.concurrent.ConcurrentHashMap
import javax.net.SocketFactory
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class TransferClient(
    private val context: Context,
    private val identityManager: TransferIdentityManager,
    private val mediaStore: TransferMediaStore
) {
    private val baseOkHttpClient = OkHttpClient()
    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()

    private data class BoundNetworkHandle(
        val socketFactory: SocketFactory?,
        val release: () -> Unit
    )

    suspend fun sendFiles(
        target: DiscoveredDevice,
        files: List<PickedFileItem>,
        localInfo: RegisterDtoV2,
        onPreflightStatus: (isConnecting: Boolean) -> Unit,
        onSessionPrepared: (sessionId: String) -> Unit,
        onFileProgress: (FileTransferProgress) -> Unit,
        onOverallError: (String) -> Unit
    ) {
        if (files.isEmpty()) return

        val networkHandle = resolveLocalWifiNetworkHandle()
        try {
            val baseUrl = buildBaseUrl(target.ip, target.port)
            onPreflightStatus(true)
            val preflightError = runPreflightCheck(
                target = target,
                baseUrl = baseUrl,
                socketFactory = networkHandle.socketFactory
            )
            onPreflightStatus(false)
            if (preflightError != null) {
                onOverallError(preflightError)
                markAllFailed(files, preflightError, onFileProgress)
                return
            }

            val prepareClient = identityManager.createPinnedOkHttpClient(
                baseClient = baseOkHttpClient,
                expectedFingerprint = target.fingerprint,
                callTimeoutSeconds = 20L,
                connectTimeoutSeconds = 5L,
                readTimeoutSeconds = 15L,
                socketFactory = networkHandle.socketFactory
            )
            val uploadClient = identityManager.createPinnedOkHttpClient(
                baseClient = baseOkHttpClient,
                expectedFingerprint = target.fingerprint,
                callTimeoutSeconds = 0L,
                connectTimeoutSeconds = 10L,
                readTimeoutSeconds = 60L,
                writeTimeoutSeconds = 60L,
                socketFactory = networkHandle.socketFactory
            )

            val fileDtos = LinkedHashMap<String, FileDto>(files.size)
            withContext(Dispatchers.IO) {
                for (item in files) {
                    ensureActive()
                    onFileProgress(
                        FileTransferProgress(
                            fileId = item.id,
                            fileName = item.fileName,
                            mimeType = item.mimeType,
                            totalBytes = item.sizeBytes,
                            transferredBytes = 0L,
                            status = FileTransferStatus.PREPARING
                        )
                    )
                    val sha = runCatching { mediaStore.computeSha256(item.uri) }.getOrNull()
                    fileDtos[item.id] = FileDto(
                        id = item.id,
                        fileName = item.fileName,
                        size = item.sizeBytes,
                        fileType = item.mimeType,
                        sha256 = sha
                    )
                }
            }

            val prepareBody = PrepareUploadRequestDto(
                info = localInfo,
                files = fileDtos
            ).toJson().toString().toRequestBody(JSON_MEDIA_TYPE)

            val prepareRequest = Request.Builder()
                .url("$baseUrl${TransferProtocol.PATH_PREPARE_UPLOAD}")
                .header(TransferProtocol.SANCTUM_HEADER, TransferProtocol.SANCTUM_HEADER_VALUE)
                .post(prepareBody)
                .build()

            val prepareResp: PrepareUploadResponseDto = try {
                val response = executeCancellable(prepareClient.newCall(prepareRequest))
                response.use { resp ->
                    val rawBody = resp.body?.string().orEmpty()
                    when (resp.code) {
                        200 -> {
                            PrepareUploadResponseDto.fromJson(JSONObject(rawBody))
                                ?: throw IOException("Malformed prepare-upload response")
                        }
                        409 -> throw TransferException("Recipient is busy with another transfer")
                        403 -> {
                            val msg = extractServerMessage(rawBody)
                            throw TransferException(msg ?: "Transfer declined or fingerprint mismatch")
                        }
                        else -> {
                            val msg = extractServerMessage(rawBody) ?: "HTTP ${resp.code}"
                            throw TransferException(msg)
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val msg = mapErrorMessage(t)
                onOverallError(msg)
                markAllFailed(files, msg, onFileProgress)
                return
            }

            val sessionId = prepareResp.sessionId
            onSessionPrepared(sessionId)

            val semaphore = Semaphore(MAX_CONCURRENT_UPLOADS)
            coroutineScope {
                files.map { item ->
                    async(Dispatchers.IO) {
                        val token = prepareResp.files[item.id]
                        if (token.isNullOrBlank()) {
                            onFileProgress(
                                FileTransferProgress(
                                    fileId = item.id,
                                    fileName = item.fileName,
                                    mimeType = item.mimeType,
                                    totalBytes = item.sizeBytes,
                                    transferredBytes = 0L,
                                    status = FileTransferStatus.FAILED,
                                    errorMessage = "Rejected by recipient"
                                )
                            )
                            return@async
                        }

                        onFileProgress(
                            FileTransferProgress(
                                fileId = item.id,
                                fileName = item.fileName,
                                mimeType = item.mimeType,
                                totalBytes = item.sizeBytes,
                                transferredBytes = 0L,
                                status = FileTransferStatus.QUEUED
                            )
                        )

                        semaphore.withPermit {
                            uploadSingleFile(
                                client = uploadClient,
                                baseUrl = baseUrl,
                                sessionId = sessionId,
                                item = item,
                                token = token,
                                onFileProgress = onFileProgress
                            )
                        }
                    }
                }.awaitAll()
            }
        } finally {
            networkHandle.release()
        }
    }

    private suspend fun runPreflightCheck(
        target: DiscoveredDevice,
        baseUrl: String,
        socketFactory: SocketFactory?
    ): String? {
        val preflightClient = identityManager.createPinnedOkHttpClient(
            baseClient = baseOkHttpClient,
            expectedFingerprint = target.fingerprint,
            callTimeoutSeconds = 6L,
            connectTimeoutSeconds = 5L,
            readTimeoutSeconds = 5L,
            writeTimeoutSeconds = 5L,
            socketFactory = socketFactory
        )
        val request = Request.Builder()
            .url("$baseUrl${TransferProtocol.PATH_INFO}")
            .header(TransferProtocol.SANCTUM_HEADER, TransferProtocol.SANCTUM_HEADER_VALUE)
            .get()
            .build()

        return try {
            executeCancellable(preflightClient.newCall(request)).use { resp ->
                if (resp.isSuccessful) {
                    null
                } else {
                    "Cannot reach ${target.alias} — HTTP ${resp.code}"
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            when {
                isFingerprintFailure(t) -> mapErrorMessage(t)
                else -> "Cannot reach ${target.alias} — turn off VPN / check hotspot isolation"
            }
        }
    }

    private fun isFingerprintFailure(t: Throwable): Boolean {
        var cur: Throwable? = t
        while (cur != null) {
            if (cur is SSLPeerUnverifiedException || cur is CertificateException || cur is SSLHandshakeException) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    private fun markAllFailed(
        files: List<PickedFileItem>,
        msg: String,
        onFileProgress: (FileTransferProgress) -> Unit
    ) {
        for (item in files) {
            onFileProgress(
                FileTransferProgress(
                    fileId = item.id,
                    fileName = item.fileName,
                    mimeType = item.mimeType,
                    totalBytes = item.sizeBytes,
                    transferredBytes = 0L,
                    status = FileTransferStatus.FAILED,
                    errorMessage = msg
                )
            )
        }
    }

    private suspend fun resolveLocalWifiNetworkHandle(): BoundNetworkHandle {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return BoundNetworkHandle(socketFactory = null, release = {})

        @Suppress("DEPRECATION")
        val existingWifi = cm.allNetworks.firstOrNull { network ->
            val caps = cm.getNetworkCapabilities(network) ?: return@firstOrNull false
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        }
        if (existingWifi != null) {
            return BoundNetworkHandle(
                socketFactory = existingWifi.socketFactory,
                release = {}
            )
        }

        val deferred = CompletableDeferred<Network?>()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = cm.getNetworkCapabilities(network)
                val nonVpn = caps == null ||
                    (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
                if (nonVpn && !deferred.isCompleted) {
                    deferred.complete(network)
                }
            }

            override fun onUnavailable() {
                if (!deferred.isCompleted) {
                    deferred.complete(null)
                }
            }
        }

        val requestRegistered = runCatching {
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                cm.requestNetwork(req, callback, 1_200)
            } else {
                cm.requestNetwork(req, callback)
            }
            true
        }.getOrDefault(false)

        if (!requestRegistered) {
            return BoundNetworkHandle(socketFactory = null, release = {})
        }

        val boundNetwork = withTimeoutOrNull(1_300L) {
            deferred.await()
        }
        if (boundNetwork == null) {
            runCatching { cm.unregisterNetworkCallback(callback) }
            // Hotspot AP host mode exposes no TRANSPORT_WIFI client network; fall back cleanly.
            return BoundNetworkHandle(socketFactory = null, release = {})
        }

        return BoundNetworkHandle(
            socketFactory = boundNetwork.socketFactory,
            release = { runCatching { cm.unregisterNetworkCallback(callback) } }
        )
    }

    private suspend fun uploadSingleFile(
        client: OkHttpClient,
        baseUrl: String,
        sessionId: String,
        item: PickedFileItem,
        token: String,
        onFileProgress: (FileTransferProgress) -> Unit
    ) {
        val encodedSession = URLEncoder.encode(sessionId, "UTF-8")
        val encodedFile = URLEncoder.encode(item.id, "UTF-8")
        val encodedToken = URLEncoder.encode(token, "UTF-8")
        val url = "$baseUrl${TransferProtocol.PATH_UPLOAD}" +
            "?sessionId=$encodedSession&fileId=$encodedFile&token=$encodedToken"

        val streamingBody = object : RequestBody() {
            override fun contentType() = OCTET_STREAM_MEDIA_TYPE

            override fun contentLength(): Long = item.sizeBytes

            override fun isOneShot(): Boolean = true

            override fun writeTo(sink: BufferedSink) {
                val input = context.contentResolver.openInputStream(item.uri)
                    ?: throw IOException("Unable to read ${item.fileName}")
                val buffer = ByteArray(64 * 1024)
                var sent = 0L
                var lastReportMs = 0L
                input.use { stream ->
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        sink.write(buffer, 0, read)
                        sent += read
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastReportMs >= 90L || sent >= item.sizeBytes) {
                            lastReportMs = now
                            onFileProgress(
                                FileTransferProgress(
                                    fileId = item.id,
                                    fileName = item.fileName,
                                    mimeType = item.mimeType,
                                    totalBytes = item.sizeBytes,
                                    transferredBytes = sent,
                                    status = FileTransferStatus.TRANSFERRING
                                )
                            )
                        }
                    }
                }
                sink.flush()
            }
        }

        val request = Request.Builder()
            .url(url)
            .header(TransferProtocol.SANCTUM_HEADER, TransferProtocol.SANCTUM_HEADER_VALUE)
            .post(streamingBody)
            .build()

        try {
            onFileProgress(
                FileTransferProgress(
                    fileId = item.id,
                    fileName = item.fileName,
                    mimeType = item.mimeType,
                    totalBytes = item.sizeBytes,
                    transferredBytes = 0L,
                    status = FileTransferStatus.TRANSFERRING
                )
            )
            executeCancellable(client.newCall(request)).use { resp ->
                if (resp.isSuccessful) {
                    onFileProgress(
                        FileTransferProgress(
                            fileId = item.id,
                            fileName = item.fileName,
                            mimeType = item.mimeType,
                            totalBytes = item.sizeBytes,
                            transferredBytes = item.sizeBytes,
                            status = FileTransferStatus.COMPLETED
                        )
                    )
                } else {
                    val raw = resp.body?.string().orEmpty()
                    val msg = when (resp.code) {
                        403 -> "Invalid token or fingerprint mismatch"
                        409 -> "Recipient blocked by another transfer"
                        422 -> "Checksum mismatch"
                        400 -> "Invalid upload request"
                        else -> extractServerMessage(raw) ?: "HTTP ${resp.code}"
                    }
                    onFileProgress(
                        FileTransferProgress(
                            fileId = item.id,
                            fileName = item.fileName,
                            mimeType = item.mimeType,
                            totalBytes = item.sizeBytes,
                            transferredBytes = 0L,
                            status = FileTransferStatus.FAILED,
                            errorMessage = msg
                        )
                    )
                }
            }
        } catch (ce: CancellationException) {
            onFileProgress(
                FileTransferProgress(
                    fileId = item.id,
                    fileName = item.fileName,
                    mimeType = item.mimeType,
                    totalBytes = item.sizeBytes,
                    transferredBytes = 0L,
                    status = FileTransferStatus.CANCELLED,
                    errorMessage = "Transfer cancelled"
                )
            )
            throw ce
        } catch (t: Throwable) {
            onFileProgress(
                FileTransferProgress(
                    fileId = item.id,
                    fileName = item.fileName,
                    mimeType = item.mimeType,
                    totalBytes = item.sizeBytes,
                    transferredBytes = 0L,
                    status = FileTransferStatus.FAILED,
                    errorMessage = mapErrorMessage(t)
                )
            )
        }
    }

    suspend fun cancelSession(target: DiscoveredDevice?, sessionId: String?) {
        activeCalls.forEach { call ->
            runCatching { call.cancel() }
        }
        activeCalls.clear()
        if (target == null || sessionId.isNullOrBlank()) return
        withContext(Dispatchers.IO) {
            val networkHandle = resolveLocalWifiNetworkHandle()
            try {
                runCatching {
                    val cancelClient = identityManager.createPinnedOkHttpClient(
                        baseClient = baseOkHttpClient,
                        expectedFingerprint = target.fingerprint,
                        callTimeoutSeconds = 4L,
                        socketFactory = networkHandle.socketFactory
                    )
                    val encodedSession = URLEncoder.encode(sessionId, "UTF-8")
                    val url = "${buildBaseUrl(target.ip, target.port)}${TransferProtocol.PATH_CANCEL}?sessionId=$encodedSession"
                    val request = Request.Builder()
                        .url(url)
                        .header(TransferProtocol.SANCTUM_HEADER, TransferProtocol.SANCTUM_HEADER_VALUE)
                        .post(ByteArray(0).toRequestBody(null))
                        .build()
                    cancelClient.newCall(request).execute().close()
                }
            } finally {
                networkHandle.release()
            }
        }
    }

    private suspend fun executeCancellable(call: Call): Response {
        activeCalls.add(call)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation {
                runCatching { call.cancel() }
                activeCalls.remove(call)
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    activeCalls.remove(call)
                    if (cont.isActive) {
                        cont.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    activeCalls.remove(call)
                    if (cont.isActive) {
                        cont.resume(response)
                    } else {
                        runCatching { response.close() }
                    }
                }
            })
        }
    }

    private fun buildBaseUrl(ip: String, port: Int): String {
        val host = if (ip.contains(':')) "[$ip]" else ip
        return "${TransferProtocol.PROTOCOL_HTTPS}://$host:$port"
    }

    private fun extractServerMessage(raw: String): String? =
        runCatching { JSONObject(raw).optString("message").takeIf { it.isNotBlank() } }.getOrNull()

    private fun mapErrorMessage(t: Throwable): String {
        var cur: Throwable? = t
        while (cur != null) {
            when (cur) {
                is TransferException -> return cur.message ?: "Transfer failed"
                is SSLPeerUnverifiedException,
                is CertificateException -> return "Fingerprint mismatch"
                is SSLHandshakeException -> return "TLS verification failed (fingerprint mismatch)"
                is SSLException -> return cur.message ?: "TLS error"
                is ConnectException -> return "Connection refused"
                is UnknownHostException,
                is NoRouteToHostException -> return "Device not found"
                is SocketTimeoutException -> return "Connection timed out"
            }
            cur = cur.cause
        }
        return t.message?.takeIf { it.isNotBlank() } ?: "Transfer failed"
    }

    private class TransferException(message: String) : IOException(message)

    companion object {
        private const val MAX_CONCURRENT_UPLOADS = 3
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val OCTET_STREAM_MEDIA_TYPE = "application/octet-stream".toMediaType()
    }
}
