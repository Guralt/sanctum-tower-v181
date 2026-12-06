package com.sanctum.tower.transfer.ui

import android.app.Application
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sanctum.tower.R
import com.sanctum.tower.app.HailData
import com.sanctum.tower.transfer.crypto.TransferIdentity
import com.sanctum.tower.transfer.crypto.TransferIdentityManager
import com.sanctum.tower.transfer.model.ActiveTransferSummary
import com.sanctum.tower.transfer.model.DiscoveredDevice
import com.sanctum.tower.transfer.model.FileTransferProgress
import com.sanctum.tower.transfer.model.FileTransferStatus
import com.sanctum.tower.transfer.model.IncomingTransferPrompt
import com.sanctum.tower.transfer.model.PickedFileItem
import com.sanctum.tower.transfer.model.RegisterDtoV2
import com.sanctum.tower.transfer.model.TransferDirection
import com.sanctum.tower.transfer.model.TransferProtocol
import com.sanctum.tower.transfer.model.formatShortFingerprint
import com.sanctum.tower.transfer.network.MulticastDiscoveryManager
import com.sanctum.tower.transfer.network.TransferClient
import com.sanctum.tower.transfer.network.TransferHttpsServer
import com.sanctum.tower.transfer.storage.TransferMediaStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class NeuralTransferUiState(
    val alias: String = HailData.neuralTransferAlias,
    val shortFingerprint: String = "…",
    val fullFingerprint: String = "",
    val isVisible: Boolean = false,
    val listeningPort: Int = TransferProtocol.DEFAULT_PORT,
    val isQuickSave: Boolean = HailData.neuralTransferQuickSave,
    val discoveredDevices: List<DiscoveredDevice> = emptyList(),
    val selectedDeviceFingerprint: String? = null,
    val pickedFiles: List<PickedFileItem> = emptyList(),
    val activeTransfer: ActiveTransferSummary? = null,
    val pendingIncomingPrompt: IncomingTransferPrompt? = null,
    val bannerError: String? = null
)

class NeuralTransferViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val identityManager = TransferIdentityManager(appContext)
    private val mediaStore = TransferMediaStore(appContext)
    private val transferClient = TransferClient(appContext, identityManager, mediaStore)

    private val _uiState = MutableStateFlow(NeuralTransferUiState())
    val uiState: StateFlow<NeuralTransferUiState> = _uiState.asStateFlow()

    private val progressLock = Any()

    @Volatile
    private var identity: TransferIdentity? = null

    private var httpsServer: TransferHttpsServer? = null
    private var discoveryManager: MulticastDiscoveryManager? = null
    private var discoveryCollectJob: Job? = null
    private var outgoingJob: Job? = null

    @Volatile
    private var activeOutgoingTarget: DiscoveredDevice? = null

    @Volatile
    private var activeOutgoingSessionId: String? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val loaded = identityManager.getOrCreateIdentity()
            identity = loaded
            _uiState.update {
                it.copy(
                    fullFingerprint = loaded.fingerprint,
                    shortFingerprint = formatShortFingerprint(loaded.fingerprint)
                )
            }
        }
    }

    fun setVisible(visible: Boolean) {
        if (visible == _uiState.value.isVisible) return
        if (visible) {
            startServerAndDiscovery()
        } else {
            shutdownVisibility(
                reason = appContext.getString(R.string.neural_transfer_error_cancelled)
            )
        }
    }

    fun refreshDiscovery() {
        if (!_uiState.value.isVisible) return
        discoveryManager?.refreshNow()
    }

    fun setAlias(newAlias: String) {
        val clean = newAlias.trim().ifEmpty { Build.MODEL }
        HailData.neuralTransferAlias = clean
        _uiState.update { it.copy(alias = clean) }
        if (_uiState.value.isVisible) {
            discoveryManager?.refreshNow()
        }
    }

    fun setQuickSave(enabled: Boolean) {
        HailData.neuralTransferQuickSave = enabled
        _uiState.update { it.copy(isQuickSave = enabled) }
    }

    fun selectDevice(device: DiscoveredDevice) {
        _uiState.update {
            it.copy(
                selectedDeviceFingerprint = device.fingerprint,
                bannerError = null
            )
        }
    }

    fun onFilesPicked(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val resolved = mediaStore.resolvePickedFiles(uris)
            if (resolved.isEmpty()) {
                _uiState.update {
                    it.copy(bannerError = appContext.getString(R.string.neural_transfer_error_no_files))
                }
            } else {
                _uiState.update {
                    it.copy(
                        pickedFiles = resolved,
                        bannerError = null
                    )
                }
            }
        }
    }

    fun clearPickedFiles() {
        _uiState.update { it.copy(pickedFiles = emptyList()) }
    }

    fun dismissTransferSummary() {
        if (_uiState.value.activeTransfer?.isActive == true) return
        _uiState.update { it.copy(activeTransfer = null, bannerError = null) }
    }

    fun dismissError() {
        _uiState.update { it.copy(bannerError = null) }
    }

    fun startOutgoingTransfer() {
        val state = _uiState.value
        if (state.activeTransfer?.isActive == true) return
        val target = state.discoveredDevices.firstOrNull {
            it.fingerprint == state.selectedDeviceFingerprint
        }
        if (target == null) {
            _uiState.update {
                it.copy(bannerError = appContext.getString(R.string.neural_transfer_error_device_not_found))
            }
            return
        }
        val filesToSend = state.pickedFiles
        if (filesToSend.isEmpty()) return

        outgoingJob?.cancel()
        outgoingJob = viewModelScope.launch(Dispatchers.IO) {
            val ensuredIdentity = identity ?: identityManager.getOrCreateIdentity().also {
                identity = it
                _uiState.update { s ->
                    s.copy(
                        fullFingerprint = it.fingerprint,
                        shortFingerprint = formatShortFingerprint(it.fingerprint)
                    )
                }
            }
            val localDto = buildLocalDto(
                fingerprint = ensuredIdentity.fingerprint,
                port = httpsServer?.boundPort ?: TransferProtocol.DEFAULT_PORT
            )

            activeOutgoingTarget = target
            activeOutgoingSessionId = null

            val initialFiles = filesToSend.map { item ->
                FileTransferProgress(
                    fileId = item.id,
                    fileName = item.fileName,
                    mimeType = item.mimeType,
                    totalBytes = item.sizeBytes,
                    transferredBytes = 0L,
                    status = FileTransferStatus.QUEUED
                )
            }
            synchronized(progressLock) {
                _uiState.update {
                    it.copy(
                        bannerError = null,
                        activeTransfer = ActiveTransferSummary(
                            sessionId = null,
                            direction = TransferDirection.OUTGOING,
                            peerAlias = target.alias,
                            peerFingerprint = target.fingerprint,
                            isAwaitingApproval = true,
                            isActive = true,
                            errorMessage = null,
                            files = initialFiles
                        )
                    )
                }
            }

            try {
                transferClient.sendFiles(
                    target = target,
                    files = filesToSend,
                    localInfo = localDto,
                    onSessionPrepared = { sessionId ->
                        activeOutgoingSessionId = sessionId
                        synchronized(progressLock) {
                            _uiState.update { s ->
                                val cur = s.activeTransfer
                                if (cur != null && cur.direction == TransferDirection.OUTGOING) {
                                    s.copy(
                                        activeTransfer = cur.copy(
                                            sessionId = sessionId,
                                            isAwaitingApproval = false
                                        )
                                    )
                                } else s
                            }
                        }
                    },
                    onFileProgress = { progress ->
                        updateFileProgress(TransferDirection.OUTGOING, activeOutgoingSessionId, progress)
                    },
                    onOverallError = { msg ->
                        _uiState.update { it.copy(bannerError = msg) }
                    }
                )

                synchronized(progressLock) {
                    _uiState.update { s ->
                        val cur = s.activeTransfer
                        if (cur != null && cur.direction == TransferDirection.OUTGOING) {
                            val allCompleted = cur.files.isNotEmpty() &&
                                cur.files.all { it.status == FileTransferStatus.COMPLETED }
                            val firstFailure = cur.files.firstOrNull {
                                it.status == FileTransferStatus.FAILED
                            }?.errorMessage
                            s.copy(
                                pickedFiles = if (allCompleted) emptyList() else s.pickedFiles,
                                bannerError = s.bannerError ?: firstFailure,
                                activeTransfer = cur.copy(
                                    isAwaitingApproval = false,
                                    isActive = false
                                )
                            )
                        } else s
                    }
                }
            } catch (_: CancellationException) {
                // Already handled by cancelActiveTransfer / shutdown
            } finally {
                activeOutgoingTarget = null
                activeOutgoingSessionId = null
            }
        }
    }

    fun cancelActiveTransfer(reason: String = appContext.getString(R.string.neural_transfer_error_cancelled)) {
        val current = _uiState.value.activeTransfer ?: return
        if (!current.isActive) return

        when (current.direction) {
            TransferDirection.OUTGOING -> {
                val target = activeOutgoingTarget
                val sessionId = activeOutgoingSessionId ?: current.sessionId
                outgoingJob?.cancel()
                outgoingJob = null
                viewModelScope.launch(Dispatchers.IO + NonCancellable) {
                    transferClient.cancelSession(target, sessionId)
                }
                synchronized(progressLock) {
                    _uiState.update { s ->
                        val active = s.activeTransfer ?: return@update s
                        val updatedFiles = active.files.map { f ->
                            if (f.status == FileTransferStatus.COMPLETED || f.status == FileTransferStatus.FAILED) {
                                f
                            } else {
                                f.copy(status = FileTransferStatus.CANCELLED, errorMessage = reason)
                            }
                        }
                        s.copy(
                            bannerError = reason,
                            activeTransfer = active.copy(
                                isAwaitingApproval = false,
                                isActive = false,
                                errorMessage = reason,
                                files = updatedFiles
                            )
                        )
                    }
                }
            }

            TransferDirection.INCOMING -> {
                httpsServer?.cancelActiveIncoming(reason)
            }
        }
    }

    fun respondToIncoming(accepted: Boolean) {
        val prompt = _uiState.value.pendingIncomingPrompt ?: return
        _uiState.update { it.copy(pendingIncomingPrompt = null) }
        httpsServer?.respondToApproval(prompt.sessionId, accepted)
    }

    fun shutdownOnLeave(reason: String) {
        val hasActivity = _uiState.value.isVisible ||
            _uiState.value.activeTransfer?.isActive == true ||
            _uiState.value.pendingIncomingPrompt != null
        if (!hasActivity) return
        shutdownVisibility(reason)
    }

    private fun startServerAndDiscovery() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val loaded = identity ?: identityManager.getOrCreateIdentity().also {
                    identity = it
                }
                val server = httpsServer ?: createServer(loaded.fingerprint).also { httpsServer = it }
                val port = server.start()

                val discovery = discoveryManager ?: MulticastDiscoveryManager(appContext) {
                    buildLocalDto(
                        fingerprint = loaded.fingerprint,
                        port = httpsServer?.boundPort ?: port
                    )
                }.also { discoveryManager = it }

                discovery.start()

                discoveryCollectJob?.cancel()
                discoveryCollectJob = viewModelScope.launch {
                    discovery.devices.collect { list ->
                        _uiState.update { state ->
                            val stillSelected = list.any {
                                it.fingerprint == state.selectedDeviceFingerprint
                            }
                            state.copy(
                                discoveredDevices = list,
                                selectedDeviceFingerprint = if (stillSelected) {
                                    state.selectedDeviceFingerprint
                                } else {
                                    state.selectedDeviceFingerprint
                                }
                            )
                        }
                    }
                }

                _uiState.update {
                    it.copy(
                        fullFingerprint = loaded.fingerprint,
                        shortFingerprint = formatShortFingerprint(loaded.fingerprint),
                        isVisible = true,
                        listeningPort = port,
                        bannerError = null
                    )
                }
            } catch (t: Throwable) {
                shutdownVisibility(
                    reason = t.message ?: appContext.getString(R.string.neural_transfer_error_generic, "Unable to start listener"),
                    setBanner = true
                )
            }
        }
    }

    private fun shutdownVisibility(reason: String, setBanner: Boolean = false) {
        if (_uiState.value.activeTransfer?.isActive == true) {
            cancelActiveTransfer(reason)
        }
        discoveryCollectJob?.cancel()
        discoveryCollectJob = null
        discoveryManager?.stop()
        discoveryManager = null
        httpsServer?.stop(reason)
        httpsServer = null

        _uiState.update {
            it.copy(
                isVisible = false,
                discoveredDevices = emptyList(),
                pendingIncomingPrompt = null,
                bannerError = if (setBanner) reason else it.bannerError
            )
        }
    }

    private fun createServer(ownFingerprint: String): TransferHttpsServer {
        return TransferHttpsServer(
            identityManager = identityManager,
            mediaStore = mediaStore,
            localInfoProvider = {
                buildLocalDto(
                    fingerprint = ownFingerprint,
                    port = httpsServer?.boundPort ?: TransferProtocol.DEFAULT_PORT
                )
            },
            isQuickSaveEnabled = { _uiState.value.isQuickSave },
            callbacks = object : TransferHttpsServer.Callbacks {
                override fun onPeerRegistered(dto: RegisterDtoV2, ip: String) {
                    discoveryManager?.upsertPeerFromHttp(dto, ip)
                }

                override fun onIncomingApprovalNeeded(prompt: IncomingTransferPrompt) {
                    _uiState.update { it.copy(pendingIncomingPrompt = prompt) }
                }

                override fun onIncomingSessionStarted(
                    sessionId: String,
                    senderAlias: String,
                    senderFingerprint: String,
                    files: List<FileTransferProgress>
                ) {
                    synchronized(progressLock) {
                        _uiState.update {
                            it.copy(
                                pendingIncomingPrompt = null,
                                bannerError = null,
                                activeTransfer = ActiveTransferSummary(
                                    sessionId = sessionId,
                                    direction = TransferDirection.INCOMING,
                                    peerAlias = senderAlias,
                                    peerFingerprint = senderFingerprint,
                                    isAwaitingApproval = false,
                                    isActive = true,
                                    files = files
                                )
                            )
                        }
                    }
                }

                override fun onIncomingFileProgress(sessionId: String, progress: FileTransferProgress) {
                    updateFileProgress(TransferDirection.INCOMING, sessionId, progress)
                }

                override fun onIncomingSessionFinished(
                    sessionId: String,
                    cancelledBySender: Boolean,
                    reason: String?
                ) {
                    synchronized(progressLock) {
                        _uiState.update { s ->
                            val clearedPrompt = if (s.pendingIncomingPrompt?.sessionId == sessionId) null else s.pendingIncomingPrompt
                            val cur = s.activeTransfer
                            if (cur != null && cur.direction == TransferDirection.INCOMING && cur.sessionId == sessionId) {
                                val updatedFiles = if (reason != null) {
                                    cur.files.map { f ->
                                        if (f.status == FileTransferStatus.COMPLETED || f.status == FileTransferStatus.FAILED) {
                                            f
                                        } else {
                                            f.copy(
                                                status = FileTransferStatus.CANCELLED,
                                                errorMessage = reason
                                            )
                                        }
                                    }
                                } else cur.files
                                val firstFailure = updatedFiles.firstOrNull {
                                    it.status == FileTransferStatus.FAILED
                                }?.errorMessage
                                s.copy(
                                    pendingIncomingPrompt = clearedPrompt,
                                    bannerError = reason ?: s.bannerError ?: firstFailure,
                                    activeTransfer = cur.copy(
                                        isActive = false,
                                        errorMessage = reason,
                                        files = updatedFiles
                                    )
                                )
                            } else {
                                s.copy(pendingIncomingPrompt = clearedPrompt)
                            }
                        }
                    }
                }
            }
        )
    }

    private fun updateFileProgress(
        direction: TransferDirection,
        sessionId: String?,
        progress: FileTransferProgress
    ) {
        synchronized(progressLock) {
            _uiState.update { state ->
                val active = state.activeTransfer ?: return@update state
                if (active.direction != direction) return@update state
                if (sessionId != null && active.sessionId != null && active.sessionId != sessionId) {
                    return@update state
                }
                val updated = active.files.map { existing ->
                    if (existing.fileId == progress.fileId) progress else existing
                }
                state.copy(activeTransfer = active.copy(files = updated))
            }
        }
    }

    private fun buildLocalDto(fingerprint: String, port: Int): RegisterDtoV2 {
        val model = buildString {
            val brand = Build.MANUFACTURER?.trim().orEmpty()
            val devModel = Build.MODEL?.trim().orEmpty()
            if (brand.isNotEmpty() && !devModel.startsWith(brand, ignoreCase = true)) {
                append(brand).append(' ')
            }
            append(devModel.ifEmpty { "Android" })
        }
        return RegisterDtoV2(
            alias = _uiState.value.alias,
            version = TransferProtocol.VERSION,
            deviceModel = model,
            deviceType = TransferProtocol.DEFAULT_DEVICE_TYPE,
            fingerprint = fingerprint,
            port = port,
            protocol = TransferProtocol.PROTOCOL_HTTPS,
            download = false
        )
    }

    override fun onCleared() {
        shutdownVisibility(
            reason = appContext.getString(R.string.neural_transfer_error_left_screen)
        )
        super.onCleared()
    }
}
