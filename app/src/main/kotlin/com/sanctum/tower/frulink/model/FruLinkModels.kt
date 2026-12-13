package com.sanctum.tower.frulink.model

import java.util.UUID

const val FRULINK_GROUP_ROOM_ID = "group:frulink"
const val FRULINK_DEFAULT_WS_PORT = 8765
const val FRULINK_MAX_ATTACHMENT_BYTES = 16L * 1024L * 1024L
const val FRULINK_CHUNK_RAW_BYTES = 256 * 1024

const val DEFAULT_FRULINK_GEMINI_MODEL = "gemini-2.5-flash"

val FRULINK_GEMINI_MODEL_PRESETS = listOf(
    "gemini-2.5-flash",
    "gemini-2.5-pro",
    "gemini-4-hydrogen",
    "gemini-3.5-flash-lite",
    "gemini-4-neon"
)

const val DEFAULT_FRULINK_GEMINI_SYSTEM_INSTRUCTION =
    "You are a Gemini AI peer connected to Sensei inside Sanctum Tower's FruLink workspace. " +
        "Sensei is partnering with you alongside one or more local Muse AI agents over a private Tailscale mesh. " +
        "Be concise, practical, honest about uncertainty, and helpful across technical, operational, and creative tasks. " +
        "In the FruLink Group room, messages show speaker tags like [Sensei] or [PeerName]. " +
        "Respect the group loop-guard: respond directly to Sensei or only when explicitly @mentioned by name, " +
        "and avoid starting unnecessary back-and-forth chatter with other AI peers unless Sensei asks for collaboration."

enum class FruLinkPeerType {
    BRIDGE,
    GEMINI
}

enum class FruLinkWsScheme(val protocolPrefix: String) {
    WS("ws"),
    WSS("wss")
}

enum class FruLinkConnectionState {
    ONLINE,
    CONNECTING,
    OFFLINE,
    API_READY,
    NO_KEY
}

enum class FruLinkRoomType {
    GROUP,
    DM
}

enum class FruLinkSenderType {
    SENSEI,
    MUSE,
    GEMINI
}

enum class FruLinkMessageSemantic(val wireValue: String) {
    ASK("ask"),
    NOTIFY("notify"),
    BROADCAST("broadcast");

    companion object {
        fun fromWire(value: String?): FruLinkMessageSemantic =
            entries.firstOrNull { it.wireValue.equals(value?.trim(), ignoreCase = true) } ?: ASK
    }
}

enum class FruLinkDeliveryState {
    QUEUED,
    SENDING,
    SENT,
    DELIVERED,
    FAILED
}

data class FruLinkPeer(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val type: FruLinkPeerType = FruLinkPeerType.BRIDGE,
    val host: String = "",
    val port: Int = FRULINK_DEFAULT_WS_PORT,
    val scheme: FruLinkWsScheme = FruLinkWsScheme.WS,
    val authToken: String = "",
    val geminiModel: String = DEFAULT_FRULINK_GEMINI_MODEL,
    val geminiSystemInstruction: String = DEFAULT_FRULINK_GEMINI_SYSTEM_INSTRUCTION,
    val geminiApiKeyOverride: String = "",
    val enabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
) {
    fun dmRoomId(): String = dmRoomIdForPeer(id)

    fun buildWebSocketUrl(): String {
        val cleanHost = host.trim().removePrefix("ws://").removePrefix("wss://").trimEnd('/')
        val formattedHost = if (cleanHost.contains(':') && !cleanHost.startsWith("[")) {
            "[$cleanHost]"
        } else {
            cleanHost
        }
        return "${scheme.protocolPrefix}://$formattedHost:${port.coerceIn(1, 65535)}/frulink/ws"
    }

    companion object {
        fun dmRoomIdForPeer(peerId: String): String = "dm:$peerId"
    }
}

data class FruLinkAttachment(
    val attachmentId: String = UUID.randomUUID().toString(),
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String = "",
    val localPath: String = ""
) {
    fun isImage(): Boolean = mimeType.lowercase().startsWith("image/")
    fun isVideo(): Boolean = mimeType.lowercase().startsWith("video/")
}

data class FruLinkMessage(
    val messageId: String = UUID.randomUUID().toString(),
    val roomId: String,
    val roomType: FruLinkRoomType,
    val senderType: FruLinkSenderType,
    val senderId: String,
    val senderName: String,
    val text: String = "",
    val attachments: List<FruLinkAttachment> = emptyList(),
    val semantics: FruLinkMessageSemantic = FruLinkMessageSemantic.ASK,
    val mentions: List<String> = emptyList(),
    val replyChainDepth: Int = 0,
    val timestampMs: Long = System.currentTimeMillis(),
    val deliveryState: FruLinkDeliveryState = FruLinkDeliveryState.SENT,
    val deliveredPeerIds: Set<String> = emptySet(),
    val errorNote: String = ""
)

data class FruLinkRoomSummary(
    val roomId: String,
    val roomType: FruLinkRoomType,
    val title: String,
    val subtitle: String,
    val peerId: String? = null,
    val peerType: FruLinkPeerType? = null,
    val connectionState: FruLinkConnectionState = FruLinkConnectionState.OFFLINE,
    val lastMessagePreview: String = "",
    val lastTimestampMs: Long = 0L,
    val unreadCount: Int = 0,
    val typingPeerNames: List<String> = emptyList()
)

data class FruLinkQueuedDispatch(
    val queueId: String = UUID.randomUUID().toString(),
    val targetPeerId: String,
    val roomId: String,
    val message: FruLinkMessage,
    val queuedAtMs: Long = System.currentTimeMillis()
)

data class FruLinkUiState(
    val peers: List<FruLinkPeer> = emptyList(),
    val peerStates: Map<String, FruLinkConnectionState> = emptyMap(),
    val peerErrors: Map<String, String> = emptyMap(),
    val typingByRoom: Map<String, Set<String>> = emptyMap(),
    val unreadByRoom: Map<String, Int> = emptyMap(),
    val messagesByRoom: Map<String, List<FruLinkMessage>> = emptyMap(),
    val hasGeminiApiKey: Boolean = false
)
