package com.sanctum.tower.frulink.network

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.os.Build
import android.util.Base64
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.sanctum.tower.R
import com.sanctum.tower.frulink.model.FRULINK_CHUNK_RAW_BYTES
import com.sanctum.tower.frulink.model.FRULINK_GROUP_ROOM_ID
import com.sanctum.tower.frulink.model.FRULINK_MAX_ATTACHMENT_BYTES
import com.sanctum.tower.frulink.model.FruLinkAttachment
import com.sanctum.tower.frulink.model.FruLinkConnectionState
import com.sanctum.tower.frulink.model.FruLinkDeliveryState
import com.sanctum.tower.frulink.model.FruLinkMessage
import com.sanctum.tower.frulink.model.FruLinkMessageSemantic
import com.sanctum.tower.frulink.model.FruLinkPeer
import com.sanctum.tower.frulink.model.FruLinkPeerType
import com.sanctum.tower.frulink.model.FruLinkQueuedDispatch
import com.sanctum.tower.frulink.model.FruLinkRoomSummary
import com.sanctum.tower.frulink.model.FruLinkRoomType
import com.sanctum.tower.frulink.model.FruLinkSenderType
import com.sanctum.tower.frulink.model.FruLinkUiState
import com.sanctum.tower.frulink.storage.FruLinkVault
import com.sanctum.tower.ui.main.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.min

object FruLinkManager {
    private const val TAG = "FruLinkManager"
    private const val CHANNEL_ID = "frulink_messages_channel"
    private const val NOTIF_BASE_ID = 203900
    private const val HEARTBEAT_INTERVAL_MS = 25_000L
    private const val CLOSE_UNAUTHORIZED = 4001
    private val RECONNECT_BACKOFF_MS = longArrayOf(1_000L, 2_000L, 5_000L, 15_000L, 30_000L)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val wsClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val geminiClient = FruLinkGeminiClient()

    private val _uiState = MutableStateFlow(FruLinkUiState())
    val uiState: StateFlow<FruLinkUiState> = _uiState.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var vault: FruLinkVault? = null

    @Volatile
    private var initialized = false

    @Volatile
    private var isPanelVisible = false

    @Volatile
    private var activeRoomId: String? = null

    @Volatile
    private var vpnServiceAttached = false

    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private data class PeerSocketSession(
        val peer: FruLinkPeer,
        var socket: WebSocket? = null,
        var authenticated: Boolean = false,
        var retryAttempt: Int = 0,
        var reconnectJob: Job? = null,
        var heartbeatJob: Job? = null,
        var authRejected: Boolean = false
    )

    private data class InboundAttachmentBuffer(
        val attachmentId: String,
        val fileName: String,
        val mimeType: String,
        val expectedBytes: Long,
        val expectedSha256: String,
        val stream: ByteArrayOutputStream = ByteArrayOutputStream(),
        val createdAtMs: Long = System.currentTimeMillis()
    )

    private val socketSessions = ConcurrentHashMap<String, PeerSocketSession>()
    private val inboundAttachments = ConcurrentHashMap<String, InboundAttachmentBuffer>()
    private val recentMessageIds = LinkedHashSet<String>()
    private val messageLock = Any()

    fun ensureStarted(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        val v = vault ?: FruLinkVault.get(ctx).also { vault = it }
        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    initialized = true
                    createNotificationChannel(ctx)
                    registerNetworkCallback(ctx)
                    loadInitialState(v)
                }
            }
        }
        reconcileConnections()
    }

    fun attachVpnService(context: Context) {
        vpnServiceAttached = true
        ensureStarted(context)
        reconnectOfflinePeersNow()
    }

    fun detachVpnService() {
        vpnServiceAttached = false
    }

    fun setPanelPresence(visible: Boolean, openRoomId: String?) {
        isPanelVisible = visible
        activeRoomId = openRoomId
        if (visible && openRoomId != null) {
            clearUnread(openRoomId)
        }
    }

    fun refreshGeminiKeyState() {
        val v = vault ?: return
        val hasKey = v.hasGeminiApiKey()
        _uiState.update { state ->
            val updatedStates = state.peerStates.toMutableMap()
            state.peers.filter { it.type == FruLinkPeerType.GEMINI }.forEach { peer ->
                updatedStates[peer.id] = computeGeminiState(peer, v)
            }
            state.copy(hasGeminiApiKey = hasKey, peerStates = updatedStates)
        }
    }

    fun getGeminiApiKey(): String = vault?.getGeminiApiKey().orEmpty()

    fun setGeminiApiKey(apiKey: String?) {
        val v = vault ?: return
        v.setGeminiApiKey(apiKey)
        refreshGeminiKeyState()
    }

    fun upsertPeer(peer: FruLinkPeer) {
        val v = vault ?: return
        val normalized = peer.copy(
            name = peer.name.trim().ifBlank { "Peer" },
            host = peer.host.trim(),
            port = peer.port.coerceIn(1, 65535)
        )
        val peers = v.upsertPeer(normalized)
        _uiState.update { state ->
            val nextMsgs = state.messagesByRoom.toMutableMap()
            val dmId = normalized.dmRoomId()
            if (!nextMsgs.containsKey(dmId)) {
                nextMsgs[dmId] = v.loadRoomMessages(dmId)
            }
            val nextStates = state.peerStates.toMutableMap()
            if (normalized.type == FruLinkPeerType.GEMINI) {
                nextStates[normalized.id] = computeGeminiState(normalized, v)
            }
            state.copy(
                peers = peers,
                messagesByRoom = nextMsgs,
                peerStates = nextStates,
                peerErrors = state.peerErrors - normalized.id
            )
        }
        reconcileConnections(forceReconnectPeerId = normalized.id)
    }

    fun deletePeer(peerId: String) {
        val v = vault ?: return
        disconnectSession(peerId)
        val peers = v.deletePeer(peerId)
        val dmId = FruLinkPeer.dmRoomIdForPeer(peerId)
        _uiState.update { state ->
            val nextUnread = state.unreadByRoom - dmId
            v.setUnreadCounts(nextUnread)
            state.copy(
                peers = peers,
                peerStates = state.peerStates - peerId,
                peerErrors = state.peerErrors - peerId,
                unreadByRoom = nextUnread,
                messagesByRoom = state.messagesByRoom - dmId
            )
        }
    }

    fun clearUnread(roomId: String) {
        val v = vault ?: return
        _uiState.update { state ->
            if ((state.unreadByRoom[roomId] ?: 0) == 0) return@update state
            val next = state.unreadByRoom - roomId
            v.setUnreadCounts(next)
            state.copy(unreadByRoom = next)
        }
    }

    fun clearRoomHistory(roomId: String) {
        val v = vault ?: return
        v.deleteRoomHistory(roomId)
        _uiState.update { state ->
            val nextMsgs = state.messagesByRoom.toMutableMap()
            nextMsgs[roomId] = emptyList()
            val nextUnread = state.unreadByRoom - roomId
            v.setUnreadCounts(nextUnread)
            state.copy(messagesByRoom = nextMsgs, unreadByRoom = nextUnread)
        }
    }

    fun reconnectPeerNow(peerId: String) {
        val session = socketSessions[peerId] ?: return
        session.authRejected = false
        session.retryAttempt = 0
        session.reconnectJob?.cancel()
        connectBridgeSession(session)
    }

    fun buildRoomSummaries(groupTitle: String, groupSubtitle: String): List<FruLinkRoomSummary> {
        val state = _uiState.value
        val out = ArrayList<FruLinkRoomSummary>()

        val groupMsgs = state.messagesByRoom[FRULINK_GROUP_ROOM_ID].orEmpty()
        val groupLast = groupMsgs.lastOrNull()
        val onlineCount = state.peers.count { peer ->
            peer.enabled && (state.peerStates[peer.id] == FruLinkConnectionState.ONLINE ||
                state.peerStates[peer.id] == FruLinkConnectionState.API_READY)
        }
        val groupOnline = if (state.peers.isNotEmpty() && onlineCount > 0) {
            FruLinkConnectionState.ONLINE
        } else {
            FruLinkConnectionState.OFFLINE
        }
        out.add(
            FruLinkRoomSummary(
                roomId = FRULINK_GROUP_ROOM_ID,
                roomType = FruLinkRoomType.GROUP,
                title = groupTitle,
                subtitle = "$onlineCount/${state.peers.size} active • $groupSubtitle",
                connectionState = groupOnline,
                lastMessagePreview = formatPreview(groupLast),
                lastTimestampMs = groupLast?.timestampMs ?: 0L,
                unreadCount = state.unreadByRoom[FRULINK_GROUP_ROOM_ID] ?: 0,
                typingPeerNames = state.typingByRoom[FRULINK_GROUP_ROOM_ID].orEmpty().toList()
            )
        )

        state.peers.sortedBy { it.name.lowercase() }.forEach { peer ->
            val dmId = peer.dmRoomId()
            val msgs = state.messagesByRoom[dmId].orEmpty()
            val last = msgs.lastOrNull()
            val subtitle = when (peer.type) {
                FruLinkPeerType.BRIDGE -> "${peer.scheme.protocolPrefix}://${peer.host}:${peer.port}"
                FruLinkPeerType.GEMINI -> "Gemini • ${peer.geminiModel}"
            }
            out.add(
                FruLinkRoomSummary(
                    roomId = dmId,
                    roomType = FruLinkRoomType.DM,
                    title = peer.name,
                    subtitle = subtitle,
                    peerId = peer.id,
                    peerType = peer.type,
                    connectionState = state.peerStates[peer.id] ?: FruLinkConnectionState.OFFLINE,
                    lastMessagePreview = formatPreview(last),
                    lastTimestampMs = last?.timestampMs ?: 0L,
                    unreadCount = state.unreadByRoom[dmId] ?: 0,
                    typingPeerNames = state.typingByRoom[dmId].orEmpty().toList()
                )
            )
        }
        return out
    }

    fun sendSenseiMessage(
        roomId: String,
        text: String,
        attachments: List<FruLinkAttachment>,
        explicitSemantic: FruLinkMessageSemantic? = null
    ) {
        val ctx = appContext ?: return
        ensureStarted(ctx)
        val trimmed = text.trimEnd()
        if (trimmed.isBlank() && attachments.isEmpty()) return

        val state = _uiState.value
        val roomType = if (roomId == FRULINK_GROUP_ROOM_ID) FruLinkRoomType.GROUP else FruLinkRoomType.DM
        val semantics = explicitSemantic ?: if (roomType == FruLinkRoomType.GROUP) {
            FruLinkMessageSemantic.BROADCAST
        } else {
            FruLinkMessageSemantic.ASK
        }
        val mentions = extractMentions(trimmed, state.peers)

        val targets = resolveTargetPeersForSensei(roomId, roomType, state.peers)
        val hasBridgeTarget = targets.any { it.type == FruLinkPeerType.BRIDGE }
        val initialDelivery = if (hasBridgeTarget) FruLinkDeliveryState.SENDING else FruLinkDeliveryState.SENT

        val message = FruLinkMessage(
            messageId = UUID.randomUUID().toString(),
            roomId = roomId,
            roomType = roomType,
            senderType = FruLinkSenderType.SENSEI,
            senderId = "sensei",
            senderName = ctx.getString(R.string.frulink_sensei_name),
            text = trimmed,
            attachments = attachments,
            semantics = semantics,
            mentions = mentions,
            replyChainDepth = 0,
            timestampMs = System.currentTimeMillis(),
            deliveryState = initialDelivery
        )

        synchronized(messageLock) { recentMessageIds.add(message.messageId) }
        appendOrUpdateMessage(message)

        scope.launch {
            dispatchMessageToTargets(message, targets, state.peers)
        }
    }

    fun retryMessage(roomId: String, messageId: String) {
        val state = _uiState.value
        val existing = state.messagesByRoom[roomId]?.firstOrNull { it.messageId == messageId } ?: return
        val targets = resolveTargetPeersForSensei(roomId, existing.roomType, state.peers)
        val updated = existing.copy(deliveryState = FruLinkDeliveryState.SENDING, errorNote = "")
        appendOrUpdateMessage(updated)
        scope.launch {
            dispatchMessageToTargets(updated, targets, state.peers)
        }
    }

    private fun resolveTargetPeersForSensei(
        roomId: String,
        roomType: FruLinkRoomType,
        peers: List<FruLinkPeer>
    ): List<FruLinkPeer> {
        return if (roomType == FruLinkRoomType.GROUP) {
            peers.filter { it.enabled }
        } else {
            val peerId = roomId.removePrefix("dm:")
            peers.filter { it.id == peerId && it.enabled }
        }
    }

    private suspend fun dispatchMessageToTargets(
        message: FruLinkMessage,
        targets: List<FruLinkPeer>,
        allPeers: List<FruLinkPeer>
    ) {
        val v = vault ?: return
        if (targets.isEmpty()) {
            updateMessageDelivery(
                message.roomId,
                message.messageId,
                FruLinkDeliveryState.FAILED,
                "No enabled target peers in this room."
            )
            return
        }

        val bridgeTargets = targets.filter { it.type == FruLinkPeerType.BRIDGE }
        val geminiTargets = targets.filter { it.type == FruLinkPeerType.GEMINI }

        var anySent = false
        var anyQueued = false

        bridgeTargets.forEach { peer ->
            val session = socketSessions[peer.id]
            val ws = session?.socket
            if (ws != null && session.authenticated) {
                val ok = sendMessageOverSocket(ws, message, allPeers)
                if (ok) {
                    anySent = true
                } else {
                    anyQueued = true
                    v.enqueueDispatch(
                        FruLinkQueuedDispatch(
                            targetPeerId = peer.id,
                            roomId = message.roomId,
                            message = message
                        )
                    )
                }
            } else {
                anyQueued = true
                v.enqueueDispatch(
                    FruLinkQueuedDispatch(
                        targetPeerId = peer.id,
                        roomId = message.roomId,
                        message = message
                    )
                )
            }
        }

        val geminiResponsive = geminiTargets.filter { peer ->
            shouldPeerRespondToMessage(peer, message)
        }

        if (geminiResponsive.isNotEmpty()) {
            anySent = true
            geminiResponsive.forEach { geminiPeer ->
                scope.launch {
                    invokeGeminiPeer(geminiPeer, message)
                }
            }
        }

        val nextState = when {
            anyQueued && !anySent -> FruLinkDeliveryState.QUEUED
            anySent -> FruLinkDeliveryState.SENT
            geminiTargets.isNotEmpty() -> FruLinkDeliveryState.SENT
            else -> FruLinkDeliveryState.QUEUED
        }
        updateMessageDelivery(message.roomId, message.messageId, nextState)
    }

    private suspend fun invokeGeminiPeer(geminiPeer: FruLinkPeer, triggerMessage: FruLinkMessage) {
        val v = vault ?: return
        val effectiveKey = v.resolveEffectiveGeminiKey(geminiPeer)
        if (effectiveKey.isBlank()) {
            val err = "Gemini API key not configured. Enter it in Settings -> FruLink."
            _uiState.update { it.copy(peerErrors = it.peerErrors + (geminiPeer.id to err)) }
            appendOrUpdateMessage(
                FruLinkMessage(
                    messageId = UUID.randomUUID().toString(),
                    roomId = triggerMessage.roomId,
                    roomType = triggerMessage.roomType,
                    senderType = FruLinkSenderType.GEMINI,
                    senderId = geminiPeer.id,
                    senderName = geminiPeer.name,
                    text = "Unable to respond: $err",
                    semantics = FruLinkMessageSemantic.NOTIFY,
                    replyChainDepth = triggerMessage.replyChainDepth + 1,
                    timestampMs = System.currentTimeMillis(),
                    deliveryState = FruLinkDeliveryState.FAILED,
                    errorNote = err
                )
            )
            return
        }

        setPeerTyping(triggerMessage.roomId, geminiPeer.name, true)
        val stateSnapshot = _uiState.value
        val roomHistory = stateSnapshot.messagesByRoom[triggerMessage.roomId].orEmpty()
        val result = geminiClient.generateReply(
            peer = geminiPeer,
            apiKey = effectiveKey,
            roomType = triggerMessage.roomType,
            history = roomHistory,
            allPeers = stateSnapshot.peers
        )
        setPeerTyping(triggerMessage.roomId, geminiPeer.name, false)

        result.onSuccess { replyText ->
            _uiState.update { it.copy(peerErrors = it.peerErrors - geminiPeer.id) }
            val currentPeers = _uiState.value.peers
            val replyMentions = extractMentions(replyText, currentPeers)
                .filterNot { it.equals(geminiPeer.name, ignoreCase = true) }
            val nextDepth = if (triggerMessage.senderType == FruLinkSenderType.SENSEI) {
                0
            } else {
                triggerMessage.replyChainDepth + 1
            }
            val replyMessage = FruLinkMessage(
                messageId = UUID.randomUUID().toString(),
                roomId = triggerMessage.roomId,
                roomType = triggerMessage.roomType,
                senderType = FruLinkSenderType.GEMINI,
                senderId = geminiPeer.id,
                senderName = geminiPeer.name,
                text = replyText,
                semantics = FruLinkMessageSemantic.NOTIFY,
                mentions = replyMentions,
                replyChainDepth = nextDepth,
                timestampMs = System.currentTimeMillis(),
                deliveryState = FruLinkDeliveryState.DELIVERED
            )
            handleInboundCompletedMessage(replyMessage, sourcePeerId = geminiPeer.id)

            // Sync Gemini group reply as context to online Muse bridges (preserving loop-guard)
            if (replyMessage.roomType == FruLinkRoomType.GROUP) {
                forwardGroupContextToBridges(replyMessage, excludePeerId = geminiPeer.id)
            }
        }.onFailure { err ->
            val msg = err.message ?: "Gemini request failed"
            _uiState.update { it.copy(peerErrors = it.peerErrors + (geminiPeer.id to msg)) }
            appendOrUpdateMessage(
                FruLinkMessage(
                    messageId = UUID.randomUUID().toString(),
                    roomId = triggerMessage.roomId,
                    roomType = triggerMessage.roomType,
                    senderType = FruLinkSenderType.GEMINI,
                    senderId = geminiPeer.id,
                    senderName = geminiPeer.name,
                    text = "Error: $msg",
                    semantics = FruLinkMessageSemantic.NOTIFY,
                    replyChainDepth = triggerMessage.replyChainDepth + 1,
                    timestampMs = System.currentTimeMillis(),
                    deliveryState = FruLinkDeliveryState.FAILED,
                    errorNote = msg
                )
            )
        }
    }

    private fun forwardGroupContextToBridges(message: FruLinkMessage, excludePeerId: String) {
        val peers = _uiState.value.peers
        val bridges = peers.filter {
            it.enabled && it.type == FruLinkPeerType.BRIDGE && it.id != excludePeerId
        }
        bridges.forEach { bridge ->
            val session = socketSessions[bridge.id] ?: return@forEach
            val ws = session.socket ?: return@forEach
            if (!session.authenticated) return@forEach
            // Loop-guard: bridges only see this as notify context unless explicitly mentioned & depth < 1
            val mentionedThisBridge = message.mentions.any {
                it.equals(bridge.name, ignoreCase = true) || it.equals(bridge.id, ignoreCase = true)
            }
            val safeSemantics = if (mentionedThisBridge && message.replyChainDepth < 1) {
                FruLinkMessageSemantic.ASK
            } else {
                FruLinkMessageSemantic.NOTIFY
            }
            val wireCopy = message.copy(semantics = safeSemantics)
            sendMessageOverSocket(ws, wireCopy, peers)
        }
    }

    private fun shouldPeerRespondToMessage(peer: FruLinkPeer, message: FruLinkMessage): Boolean {
        if (!peer.enabled) return false
        if (message.senderId == peer.id) return false
        if (message.roomType == FruLinkRoomType.DM) {
            return message.roomId == peer.dmRoomId() &&
                message.senderType == FruLinkSenderType.SENSEI &&
                message.semantics != FruLinkMessageSemantic.NOTIFY
        }
        // Group Loop-Guard:
        val mentionedMe = message.mentions.any {
            it.equals(peer.name, ignoreCase = true) || it.equals(peer.id, ignoreCase = true)
        }
        return if (message.senderType == FruLinkSenderType.SENSEI) {
            if (message.semantics == FruLinkMessageSemantic.NOTIFY) {
                mentionedMe
            } else {
                message.mentions.isEmpty() || mentionedMe
            }
        } else {
            mentionedMe && message.replyChainDepth < 1
        }
    }

    private fun extractMentions(text: String, peers: List<FruLinkPeer>): List<String> {
        if (text.isBlank() || !text.contains('@')) return emptyList()
        val matched = LinkedHashSet<String>()
        val lower = text.lowercase()
        peers.forEach { peer ->
            val nameLower = peer.name.trim().lowercase()
            if (nameLower.isNotEmpty() && lower.contains("@$nameLower")) {
                matched.add(peer.name)
            }
        }
        return matched.toList()
    }

    private fun loadInitialState(v: FruLinkVault) {
        val peers = v.getPeers()
        val roomIds = buildList {
            add(FRULINK_GROUP_ROOM_ID)
            peers.forEach { add(it.dmRoomId()) }
        }
        val history = v.loadAllRoomMessages(roomIds)
        synchronized(messageLock) {
            history.values.flatten().forEach { recentMessageIds.add(it.messageId) }
        }
        val states = LinkedHashMap<String, FruLinkConnectionState>()
        peers.forEach { peer ->
            states[peer.id] = when (peer.type) {
                FruLinkPeerType.GEMINI -> computeGeminiState(peer, v)
                FruLinkPeerType.BRIDGE -> if (peer.enabled) FruLinkConnectionState.CONNECTING else FruLinkConnectionState.OFFLINE
            }
        }
        _uiState.value = FruLinkUiState(
            peers = peers,
            peerStates = states,
            unreadByRoom = v.getUnreadCounts(),
            messagesByRoom = history,
            hasGeminiApiKey = v.hasGeminiApiKey()
        )
    }

    private fun computeGeminiState(peer: FruLinkPeer, v: FruLinkVault): FruLinkConnectionState = when {
        !peer.enabled -> FruLinkConnectionState.OFFLINE
        v.resolveEffectiveGeminiKey(peer).isNotBlank() -> FruLinkConnectionState.API_READY
        else -> FruLinkConnectionState.NO_KEY
    }

    private fun reconcileConnections(forceReconnectPeerId: String? = null) {
        val v = vault ?: return
        val peers = v.getPeers()
        val activeBridgeIds = peers.filter { it.enabled && it.type == FruLinkPeerType.BRIDGE }.map { it.id }.toSet()

        socketSessions.keys.toList().forEach { id ->
            if (id !in activeBridgeIds) {
                disconnectSession(id)
            }
        }

        peers.forEach { peer ->
            if (peer.type == FruLinkPeerType.BRIDGE && peer.enabled) {
                val existing = socketSessions[peer.id]
                val needsRestart = existing == null ||
                    forceReconnectPeerId == peer.id ||
                    existing.peer.buildWebSocketUrl() != peer.buildWebSocketUrl() ||
                    existing.peer.authToken != peer.authToken
                if (needsRestart) {
                    disconnectSession(peer.id)
                    val session = PeerSocketSession(peer = peer)
                    socketSessions[peer.id] = session
                    connectBridgeSession(session)
                }
            } else {
                updatePeerState(peer.id, computeGeminiState(peer, v))
            }
        }
    }

    private fun reconnectOfflinePeersNow() {
        socketSessions.values.forEach { session ->
            if (!session.authRejected && session.socket == null && session.peer.enabled) {
                session.retryAttempt = 0
                session.reconnectJob?.cancel()
                connectBridgeSession(session)
            }
        }
    }

    private fun connectBridgeSession(session: PeerSocketSession) {
        val peer = session.peer
        if (peer.host.isBlank() || peer.authToken.isBlank()) {
            updatePeerState(peer.id, FruLinkConnectionState.OFFLINE, "Missing host or auth token")
            return
        }
        session.reconnectJob?.cancel()
        session.heartbeatJob?.cancel()
        runCatching { session.socket?.cancel() }
        session.authenticated = false
        updatePeerState(peer.id, FruLinkConnectionState.CONNECTING)

        val url = runCatching { peer.buildWebSocketUrl() }.getOrElse {
            updatePeerState(peer.id, FruLinkConnectionState.OFFLINE, it.message ?: "Invalid WebSocket URL")
            return
        }

        val request = runCatching {
            Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer ${peer.authToken}")
                .build()
        }.getOrElse {
            updatePeerState(peer.id, FruLinkConnectionState.OFFLINE, it.message ?: "Invalid endpoint")
            return
        }

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (socketSessions[peer.id] !== session) {
                    webSocket.close(1000, "Superseded")
                    return
                }
                val hello = JSONObject().apply {
                    put("type", "hello")
                    put("id", UUID.randomUUID().toString())
                    put("ts", System.currentTimeMillis())
                    put("protocolVersion", 1)
                    put("clientName", "SanctumTower-Android")
                    put("token", peer.authToken)
                    put("peerId", peer.id)
                    put("roomIds", JSONArray(listOf(FRULINK_GROUP_ROOM_ID, peer.dmRoomId())))
                }
                webSocket.send(hello.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (socketSessions[peer.id] !== session) return
                handleIncomingSocketFrame(session, webSocket, text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (socketSessions[peer.id] !== session) return
                handleSocketClosedOrFailed(session, code, reason)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (socketSessions[peer.id] !== session) return
                val msg = t.message ?: response?.message ?: "Connection failed"
                handleSocketClosedOrFailed(session, response?.code ?: -1, msg)
            }
        }

        session.socket = wsClient.newWebSocket(request, listener)
    }

    private fun handleSocketClosedOrFailed(session: PeerSocketSession, code: Int, reason: String) {
        session.heartbeatJob?.cancel()
        session.socket = null
        session.authenticated = false
        clearTypingForPeer(session.peer.name)

        if (code == CLOSE_UNAUTHORIZED) {
            session.authRejected = true
            updatePeerState(session.peer.id, FruLinkConnectionState.OFFLINE, "Unauthorized (4001)")
            return
        }

        val label = if (reason.isNotBlank()) reason else "Disconnected"
        updatePeerState(session.peer.id, FruLinkConnectionState.OFFLINE, label)
        scheduleReconnect(session)
    }

    private fun scheduleReconnect(session: PeerSocketSession) {
        if (!session.peer.enabled || session.authRejected) return
        if (session.reconnectJob?.isActive == true) return
        val idx = min(session.retryAttempt, RECONNECT_BACKOFF_MS.lastIndex)
        val delayMs = RECONNECT_BACKOFF_MS[idx]
        session.retryAttempt++
        session.reconnectJob = scope.launch {
            delay(delayMs)
            if (isActive && socketSessions[session.peer.id] === session && session.peer.enabled) {
                connectBridgeSession(session)
            }
        }
    }

    private fun startHeartbeat(session: PeerSocketSession, webSocket: WebSocket) {
        session.heartbeatJob?.cancel()
        session.heartbeatJob = scope.launch {
            while (isActive && socketSessions[session.peer.id] === session && session.authenticated) {
                delay(HEARTBEAT_INTERVAL_MS)
                val ping = JSONObject().apply {
                    put("type", "ping")
                    put("id", UUID.randomUUID().toString())
                    put("ts", System.currentTimeMillis())
                }
                if (!webSocket.send(ping.toString())) break
            }
        }
    }

    private fun disconnectSession(peerId: String) {
        socketSessions.remove(peerId)?.let { session ->
            session.reconnectJob?.cancel()
            session.heartbeatJob?.cancel()
            session.authenticated = false
            runCatching { session.socket?.close(1000, "Peer disabled or removed") }
            session.socket = null
        }
    }

    private fun handleIncomingSocketFrame(session: PeerSocketSession, webSocket: WebSocket, raw: String) {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
        when (json.optString("type")) {
            "auth_ok" -> {
                session.authenticated = true
                session.authRejected = false
                session.retryAttempt = 0
                updatePeerState(session.peer.id, FruLinkConnectionState.ONLINE, "")
                startHeartbeat(session, webSocket)
                scope.launch { flushQueuedDispatchesForPeer(session.peer, webSocket) }
            }

            "auth_error" -> {
                val reason = json.optString("reason", "Authentication rejected")
                session.authRejected = true
                session.authenticated = false
                updatePeerState(session.peer.id, FruLinkConnectionState.OFFLINE, reason)
                webSocket.close(CLOSE_UNAUTHORIZED, reason)
            }

            "ping" -> {
                val pong = JSONObject().apply {
                    put("type", "pong")
                    put("id", UUID.randomUUID().toString())
                    put("ts", System.currentTimeMillis())
                    put("replyTo", json.optString("id", ""))
                }
                webSocket.send(pong.toString())
            }

            "pong" -> Unit

            "presence" -> {
                val status = json.optString("status", "online").lowercase()
                val mapped = if (status == "online") {
                    FruLinkConnectionState.ONLINE
                } else {
                    FruLinkConnectionState.OFFLINE
                }
                updatePeerState(session.peer.id, mapped)
            }

            "typing" -> {
                val roomId = normalizeInboundRoomId(json.optString("roomId", ""), session.peer)
                val peerName = json.optString("peerName", session.peer.name).ifBlank { session.peer.name }
                val isTyping = json.optBoolean("isTyping", false)
                setPeerTyping(roomId, peerName, isTyping)
            }

            "ack" -> {
                val msgId = json.optString("messageId", "")
                val roomId = normalizeInboundRoomId(json.optString("roomId", ""), session.peer)
                val status = json.optString("status", "delivered").lowercase()
                val err = json.optString("error", "")
                if (msgId.isNotBlank()) {
                    when (status) {
                        "delivered", "received" -> markPeerDelivered(roomId, msgId, session.peer.id)
                        "error" -> updateMessageDelivery(roomId, msgId, FruLinkDeliveryState.FAILED, err)
                    }
                }
            }

            "attachment_start" -> handleAttachmentStart(json)
            "attachment_chunk" -> handleAttachmentChunk(json)
            "attachment_end" -> handleAttachmentEnd(json, webSocket)

            "message" -> handleInboundSocketMessage(session, webSocket, json)
        }
    }

    private fun handleAttachmentStart(json: JSONObject) {
        val attId = json.optString("attachmentId", "")
        if (attId.isBlank()) return
        val totalBytes = json.optLong("totalBytes", 0L)
        if (totalBytes > FRULINK_MAX_ATTACHMENT_BYTES) return
        inboundAttachments[attId] = InboundAttachmentBuffer(
            attachmentId = attId,
            fileName = json.optString("fileName", "attachment"),
            mimeType = json.optString("mimeType", "application/octet-stream"),
            expectedBytes = totalBytes,
            expectedSha256 = json.optString("sha256", "")
        )
    }

    private fun handleAttachmentChunk(json: JSONObject) {
        val attId = json.optString("attachmentId", "")
        val buf = inboundAttachments[attId] ?: return
        val data = json.optString("data", "")
        if (data.isEmpty()) return
        val bytes = runCatching { Base64.decode(data, Base64.DEFAULT) }.getOrNull() ?: return
        if (buf.stream.size() + bytes.size > FRULINK_MAX_ATTACHMENT_BYTES) {
            inboundAttachments.remove(attId)
            return
        }
        buf.stream.write(bytes)
    }

    private fun handleAttachmentEnd(json: JSONObject, webSocket: WebSocket) {
        val attId = json.optString("attachmentId", "")
        val buf = inboundAttachments.remove(attId) ?: return
        val v = vault ?: return
        val bytes = buf.stream.toByteArray()
        val actualSha = sha256Hex(bytes)
        val expectedSha = json.optString("sha256", buf.expectedSha256)
        if (expectedSha.isNotBlank() && !actualSha.equals(expectedSha, ignoreCase = true)) {
            sendAttachmentAck(webSocket, attId, "error", "SHA-256 mismatch")
            return
        }
        runCatching {
            val outFile = v.createSafeMediaFile(attId, buf.fileName)
            outFile.writeBytes(bytes)
            completedAttachments[attId] = FruLinkAttachment(
                attachmentId = attId,
                fileName = buf.fileName,
                mimeType = buf.mimeType,
                sizeBytes = outFile.length(),
                sha256 = actualSha,
                localPath = outFile.absolutePath
            )
            sendAttachmentAck(webSocket, attId, "complete", null)
        }.onFailure {
            sendAttachmentAck(webSocket, attId, "error", it.message ?: "Write failed")
        }
    }

    private val completedAttachments = ConcurrentHashMap<String, FruLinkAttachment>()

    private fun sendAttachmentAck(webSocket: WebSocket, attId: String, status: String, error: String?) {
        val ack = JSONObject().apply {
            put("type", "attachment_ack")
            put("id", UUID.randomUUID().toString())
            put("ts", System.currentTimeMillis())
            put("attachmentId", attId)
            put("status", status)
            if (!error.isNullOrBlank()) put("error", error)
        }
        webSocket.send(ack.toString())
    }

    private fun handleInboundSocketMessage(session: PeerSocketSession, webSocket: WebSocket, json: JSONObject) {
        val v = vault ?: return
        val peer = session.peer
        val msgId = json.optString("messageId", "").ifBlank {
            json.optString("id", UUID.randomUUID().toString())
        }
        val roomId = normalizeInboundRoomId(json.optString("roomId", ""), peer)
        val roomType = if (roomId == FRULINK_GROUP_ROOM_ID) FruLinkRoomType.GROUP else FruLinkRoomType.DM
        val senderName = json.optString("senderName", peer.name).ifBlank { peer.name }
        val text = json.optString("text", "")
        val semantics = FruLinkMessageSemantic.fromWire(json.optString("semantics", "notify"))
        val depth = json.optInt("replyChainDepth", 0)
        val ts = json.optLong("ts", System.currentTimeMillis())

        val mentions = ArrayList<String>()
        val mentionsArr = json.optJSONArray("mentions")
        if (mentionsArr != null) {
            for (i in 0 until mentionsArr.length()) {
                val m = mentionsArr.optString(i, "").trim()
                if (m.isNotEmpty()) mentions.add(m)
            }
        }
        if (mentions.isEmpty()) {
            mentions.addAll(extractMentions(text, _uiState.value.peers))
        }

        val resolvedAttachments = ArrayList<FruLinkAttachment>()
        val attArr = json.optJSONArray("attachments")
        if (attArr != null) {
            for (i in 0 until attArr.length()) {
                val a = attArr.optJSONObject(i) ?: continue
                val attId = a.optString("attachmentId", UUID.randomUUID().toString())
                val preassembled = completedAttachments.remove(attId)
                if (preassembled != null) {
                    resolvedAttachments.add(preassembled)
                    continue
                }
                val inlineB64 = a.optString("inlineBase64", "")
                val fileName = a.optString("fileName", "file")
                val mimeType = a.optString("mimeType", "application/octet-stream")
                var localPath = ""
                var actualSize = a.optLong("sizeBytes", 0L)
                var actualSha = a.optString("sha256", "")
                if (inlineB64.isNotEmpty()) {
                    runCatching {
                        val bytes = Base64.decode(inlineB64, Base64.DEFAULT)
                        if (bytes.size <= FRULINK_MAX_ATTACHMENT_BYTES) {
                            val outFile = v.createSafeMediaFile(attId, fileName)
                            outFile.writeBytes(bytes)
                            localPath = outFile.absolutePath
                            actualSize = outFile.length()
                            actualSha = sha256Hex(bytes)
                        }
                    }
                }
                resolvedAttachments.add(
                    FruLinkAttachment(
                        attachmentId = attId,
                        fileName = fileName,
                        mimeType = mimeType,
                        sizeBytes = actualSize,
                        sha256 = actualSha,
                        localPath = localPath
                    )
                )
            }
        }

        setPeerTyping(roomId, senderName, false)

        val message = FruLinkMessage(
            messageId = msgId,
            roomId = roomId,
            roomType = roomType,
            senderType = FruLinkSenderType.MUSE,
            senderId = peer.id,
            senderName = senderName,
            text = text,
            attachments = resolvedAttachments,
            semantics = semantics,
            mentions = mentions,
            replyChainDepth = depth,
            timestampMs = ts,
            deliveryState = FruLinkDeliveryState.DELIVERED
        )

        val ack = JSONObject().apply {
            put("type", "ack")
            put("id", UUID.randomUUID().toString())
            put("ts", System.currentTimeMillis())
            put("messageId", msgId)
            put("roomId", roomId)
            put("status", "delivered")
        }
        webSocket.send(ack.toString())

        val accepted = handleInboundCompletedMessage(message, sourcePeerId = peer.id)
        if (!accepted) return

        // In Group room: notify Gemini / other bridges ONLY when loop-guard explicitly allows (@mention + depth < 1)
        if (roomType == FruLinkRoomType.GROUP) {
            val allPeers = _uiState.value.peers
            allPeers.filter { it.enabled && it.id != peer.id && it.type == FruLinkPeerType.GEMINI }
                .filter { shouldPeerRespondToMessage(it, message) }
                .forEach { geminiPeer ->
                    scope.launch { invokeGeminiPeer(geminiPeer, message) }
                }
            forwardGroupContextToBridges(message, excludePeerId = peer.id)
        }
    }

    private fun handleInboundCompletedMessage(message: FruLinkMessage, sourcePeerId: String): Boolean {
        synchronized(messageLock) {
            if (!recentMessageIds.add(message.messageId)) return false
        }
        appendOrUpdateMessage(message)

        val currentlyReadingRoom = isPanelVisible && activeRoomId == message.roomId
        if (!currentlyReadingRoom) {
            incrementUnread(message.roomId)
            postMessageNotification(message, sourcePeerId)
        }
        return true
    }

    private suspend fun flushQueuedDispatchesForPeer(peer: FruLinkPeer, webSocket: WebSocket) {
        val v = vault ?: return
        val allPeers = _uiState.value.peers
        val queued = v.loadOutboundQueue().filter { it.targetPeerId == peer.id }
        for (item in queued) {
            if (sendMessageOverSocket(webSocket, item.message, allPeers)) {
                v.removeQueuedItem(item.queueId)
                markPeerDelivered(item.roomId, item.message.messageId, peer.id)
            } else {
                break
            }
        }
    }

    private fun sendMessageOverSocket(
        webSocket: WebSocket,
        message: FruLinkMessage,
        allPeers: List<FruLinkPeer>
    ): Boolean {
        for (att in message.attachments) {
            val file = if (att.localPath.isNotBlank()) File(att.localPath) else null
            if (file != null && file.exists() && file.isFile) {
                if (!streamAttachmentChunks(webSocket, message.roomId, att, file)) {
                    return false
                }
            }
        }

        val participantsArr = JSONArray().apply {
            allPeers.filter { it.enabled }.forEach { p ->
                put(
                    JSONObject().apply {
                        put("id", p.id)
                        put("name", p.name)
                        put("type", if (p.type == FruLinkPeerType.GEMINI) "gemini" else "muse")
                    }
                )
            }
        }

        val attArray = JSONArray().apply {
            message.attachments.forEach { att ->
                put(
                    JSONObject().apply {
                        put("attachmentId", att.attachmentId)
                        put("fileName", att.fileName)
                        put("mimeType", att.mimeType)
                        put("sizeBytes", att.sizeBytes)
                        put("sha256", att.sha256)
                    }
                )
            }
        }

        val payload = JSONObject().apply {
            put("type", "message")
            put("id", UUID.randomUUID().toString())
            put("ts", message.timestampMs)
            put("messageId", message.messageId)
            put("roomId", message.roomId)
            put("roomType", if (message.roomType == FruLinkRoomType.GROUP) "group" else "dm")
            put("senderType", message.senderType.name.lowercase())
            put("senderId", message.senderId)
            put("senderName", message.senderName)
            put("semantics", message.semantics.wireValue)
            put("mentions", JSONArray(message.mentions))
            put("replyChainDepth", message.replyChainDepth)
            put("participants", participantsArr)
            put("text", message.text)
            put("attachments", attArray)
        }
        return runCatching { webSocket.send(payload.toString()) }.getOrDefault(false)
    }

    private fun streamAttachmentChunks(
        webSocket: WebSocket,
        roomId: String,
        att: FruLinkAttachment,
        file: File
    ): Boolean {
        val length = file.length()
        if (length > FRULINK_MAX_ATTACHMENT_BYTES) return false
        val totalChunks = ((length + FRULINK_CHUNK_RAW_BYTES - 1) / FRULINK_CHUNK_RAW_BYTES).toInt().coerceAtLeast(1)

        val startFrame = JSONObject().apply {
            put("type", "attachment_start")
            put("id", UUID.randomUUID().toString())
            put("ts", System.currentTimeMillis())
            put("attachmentId", att.attachmentId)
            put("roomId", roomId)
            put("fileName", att.fileName)
            put("mimeType", att.mimeType)
            put("totalBytes", length)
            put("totalChunks", totalChunks)
            put("sha256", att.sha256)
        }
        if (!webSocket.send(startFrame.toString())) return false

        val buffer = ByteArray(FRULINK_CHUNK_RAW_BYTES)
        FileInputStream(file).use { input ->
            var chunkIndex = 0
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                val b64 = Base64.encodeToString(buffer, 0, read, Base64.NO_WRAP)
                val chunkFrame = JSONObject().apply {
                    put("type", "attachment_chunk")
                    put("id", UUID.randomUUID().toString())
                    put("ts", System.currentTimeMillis())
                    put("attachmentId", att.attachmentId)
                    put("index", chunkIndex++)
                    put("data", b64)
                }
                if (!webSocket.send(chunkFrame.toString())) return false
            }
        }

        val endFrame = JSONObject().apply {
            put("type", "attachment_end")
            put("id", UUID.randomUUID().toString())
            put("ts", System.currentTimeMillis())
            put("attachmentId", att.attachmentId)
            put("sha256", att.sha256)
        }
        return webSocket.send(endFrame.toString())
    }

    private fun appendOrUpdateMessage(message: FruLinkMessage) {
        val v = vault ?: return
        synchronized(messageLock) {
            _uiState.update { state ->
                val list = state.messagesByRoom[message.roomId].orEmpty().toMutableList()
                val idx = list.indexOfFirst { it.messageId == message.messageId }
                if (idx >= 0) list[idx] = message else list.add(message)
                v.saveRoomMessages(message.roomId, list)
                val nextMap = state.messagesByRoom.toMutableMap()
                nextMap[message.roomId] = list
                state.copy(messagesByRoom = nextMap)
            }
        }
    }

    private fun updateMessageDelivery(
        roomId: String,
        messageId: String,
        deliveryState: FruLinkDeliveryState,
        errorNote: String = ""
    ) {
        val v = vault ?: return
        synchronized(messageLock) {
            _uiState.update { state ->
                val list = state.messagesByRoom[roomId].orEmpty().toMutableList()
                val idx = list.indexOfFirst { it.messageId == messageId }
                if (idx < 0) return@update state
                val current = list[idx]
                list[idx] = current.copy(
                    deliveryState = deliveryState,
                    errorNote = errorNote
                )
                v.saveRoomMessages(roomId, list)
                val nextMap = state.messagesByRoom.toMutableMap()
                nextMap[roomId] = list
                state.copy(messagesByRoom = nextMap)
            }
        }
    }

    private fun markPeerDelivered(roomId: String, messageId: String, peerId: String) {
        val v = vault ?: return
        synchronized(messageLock) {
            _uiState.update { state ->
                val list = state.messagesByRoom[roomId].orEmpty().toMutableList()
                val idx = list.indexOfFirst { it.messageId == messageId }
                if (idx < 0) return@update state
                val current = list[idx]
                val nextDelivered = current.deliveredPeerIds + peerId
                val nextState = if (current.roomType == FruLinkRoomType.DM ||
                    nextDelivered.size >= state.peers.count { it.enabled && it.type == FruLinkPeerType.BRIDGE }
                ) {
                    FruLinkDeliveryState.DELIVERED
                } else {
                    FruLinkDeliveryState.SENT
                }
                list[idx] = current.copy(
                    deliveredPeerIds = nextDelivered,
                    deliveryState = nextState
                )
                v.saveRoomMessages(roomId, list)
                val nextMap = state.messagesByRoom.toMutableMap()
                nextMap[roomId] = list
                state.copy(messagesByRoom = nextMap)
            }
        }
    }

    private fun incrementUnread(roomId: String) {
        val v = vault ?: return
        _uiState.update { state ->
            val current = state.unreadByRoom[roomId] ?: 0
            val next = state.unreadByRoom + (roomId to (current + 1))
            v.setUnreadCounts(next)
            state.copy(unreadByRoom = next)
        }
    }

    private fun updatePeerState(peerId: String, stateValue: FruLinkConnectionState, error: String? = null) {
        _uiState.update { state ->
            val nextErrors = if (error != null) {
                if (error.isBlank()) state.peerErrors - peerId else state.peerErrors + (peerId to error)
            } else {
                state.peerErrors
            }
            state.copy(
                peerStates = state.peerStates + (peerId to stateValue),
                peerErrors = nextErrors
            )
        }
    }

    private fun setPeerTyping(roomId: String, peerName: String, isTyping: Boolean) {
        _uiState.update { state ->
            val current = state.typingByRoom[roomId].orEmpty()
            val updated = if (isTyping) current + peerName else current - peerName
            val nextMap = if (updated.isEmpty()) {
                state.typingByRoom - roomId
            } else {
                state.typingByRoom + (roomId to updated)
            }
            state.copy(typingByRoom = nextMap)
        }
    }

    private fun clearTypingForPeer(peerName: String) {
        _uiState.update { state ->
            val next = LinkedHashMap<String, Set<String>>()
            state.typingByRoom.forEach { (roomId, names) ->
                val filtered = names - peerName
                if (filtered.isNotEmpty()) next[roomId] = filtered
            }
            state.copy(typingByRoom = next)
        }
    }

    private fun formatPreview(msg: FruLinkMessage?): String {
        if (msg == null) return ""
        val content = when {
            msg.text.isNotBlank() -> msg.text.replace('\n', ' ')
            msg.attachments.isNotEmpty() -> "[${msg.attachments.first().fileName}]"
            else -> ""
        }
        return if (msg.roomType == FruLinkRoomType.GROUP && content.isNotBlank()) {
            "${msg.senderName}: $content"
        } else {
            content
        }
    }

    private fun normalizeInboundRoomId(rawRoomId: String, peer: FruLinkPeer): String {
        val trimmed = rawRoomId.trim()
        return if (trimmed == FRULINK_GROUP_ROOM_ID) {
            FRULINK_GROUP_ROOM_ID
        } else {
            peer.dmRoomId()
        }
    }

    private fun createNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.frulink_notif_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.frulink_notif_channel_desc)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun postMessageNotification(message: FruLinkMessage, sourcePeerId: String) {
        val ctx = appContext ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                ctx,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val openIntent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            putExtra(MainActivity.EXTRA_OPEN_FRULINK, true)
            putExtra(MainActivity.EXTRA_OPEN_FRULINK_ROOM_ID, message.roomId)
        }
        val pi = PendingIntent.getActivity(
            ctx,
            message.roomId.hashCode(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (message.roomType == FruLinkRoomType.GROUP) {
            "${ctx.getString(R.string.frulink_group_room_title)} • ${message.senderName}"
        } else {
            message.senderName
        }
        val body = when {
            message.text.isNotBlank() -> message.text
            message.attachments.isNotEmpty() -> "Sent attachment: ${message.attachments.first().fileName}"
            else -> ctx.getString(R.string.frulink_title)
        }

        val notif = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_outline_all_inclusive)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        val notifId = NOTIF_BASE_ID + ((message.roomId.hashCode() xor sourcePeerId.hashCode()) and 0x7FFF)
        runCatching {
            NotificationManagerCompat.from(ctx).notify(notifId, notif)
        }.onFailure {
            Log.w(TAG, "Failed to post FruLink notification: ${it.message}")
        }
    }

    private fun registerNetworkCallback(context: Context) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                reconnectOfflinePeersNow()
            }
        }
        networkCallback = callback
        runCatching {
            cm.registerNetworkCallback(NetworkRequest.Builder().build(), callback)
        }
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
