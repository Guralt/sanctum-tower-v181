package com.sanctum.tower.frulink.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import com.sanctum.tower.frulink.model.DEFAULT_FRULINK_GEMINI_MODEL
import com.sanctum.tower.frulink.model.DEFAULT_FRULINK_GEMINI_SYSTEM_INSTRUCTION
import com.sanctum.tower.frulink.model.FRULINK_DEFAULT_WS_PORT
import com.sanctum.tower.frulink.model.FRULINK_GROUP_ROOM_ID
import com.sanctum.tower.frulink.model.FruLinkAttachment
import com.sanctum.tower.frulink.model.FruLinkDeliveryState
import com.sanctum.tower.frulink.model.FruLinkMessage
import com.sanctum.tower.frulink.model.FruLinkMessageSemantic
import com.sanctum.tower.frulink.model.FruLinkPeer
import com.sanctum.tower.frulink.model.FruLinkPeerType
import com.sanctum.tower.frulink.model.FruLinkQueuedDispatch
import com.sanctum.tower.frulink.model.FruLinkRoomType
import com.sanctum.tower.frulink.model.FruLinkSenderType
import com.sanctum.tower.frulink.model.FruLinkWsScheme
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class FruLinkVault private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val historyDir = File(appContext.filesDir, HISTORY_DIR_NAME).apply { mkdirs() }
    val mediaDir = File(appContext.filesDir, MEDIA_DIR_NAME).apply { mkdirs() }
    val cameraCacheDir = File(appContext.cacheDir, CAMERA_DIR_NAME).apply { mkdirs() }

    private val ioLock = Any()

    companion object {
        private const val PREFS_NAME = "sanctum_frulink_vault"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "SanctumTower_FruLinkVaultKey"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_LENGTH = 128

        private const val KEY_PEERS_JSON = "frulink_peers_json"
        private const val KEY_GEMINI_API_KEY_ENC = "frulink_gemini_api_key_enc"
        private const val KEY_OUTBOUND_QUEUE_JSON = "frulink_outbound_queue_json"
        private const val KEY_UNREAD_JSON = "frulink_unread_json"

        private const val HISTORY_DIR_NAME = "frulink_history"
        private const val MEDIA_DIR_NAME = "frulink_media"
        private const val CAMERA_DIR_NAME = "frulink_camera"
        private const val MAX_HISTORY_PER_ROOM = 300
        private const val MAX_QUEUE_ENTRIES = 500

        @Volatile
        private var instance: FruLinkVault? = null

        fun get(context: Context): FruLinkVault =
            instance ?: synchronized(this) {
                instance ?: FruLinkVault(context.applicationContext).also { instance = it }
            }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun encrypt(plainText: String?): String? {
        if (plainText.isNullOrEmpty()) return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + encrypted.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (_: Exception) {
            null
        }
    }

    private fun decrypt(encoded: String?): String? {
        if (encoded.isNullOrEmpty()) return null
        return try {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size <= GCM_IV_LENGTH) return null
            val iv = ByteArray(GCM_IV_LENGTH)
            val cipherBytes = ByteArray(combined.size - GCM_IV_LENGTH)
            System.arraycopy(combined, 0, iv, 0, GCM_IV_LENGTH)
            System.arraycopy(combined, GCM_IV_LENGTH, cipherBytes, 0, cipherBytes.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(GCM_TAG_LENGTH, iv))
            String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    fun getGeminiApiKey(): String = synchronized(ioLock) {
        decrypt(prefs.getString(KEY_GEMINI_API_KEY_ENC, null)).orEmpty()
    }

    fun hasGeminiApiKey(): Boolean = synchronized(ioLock) {
        !prefs.getString(KEY_GEMINI_API_KEY_ENC, null).isNullOrBlank() &&
            getGeminiApiKey().isNotBlank()
    }

    fun setGeminiApiKey(apiKey: String?) {
        synchronized(ioLock) {
            val trimmed = apiKey?.trim().orEmpty()
            prefs.edit {
                if (trimmed.isEmpty()) {
                    remove(KEY_GEMINI_API_KEY_ENC)
                } else {
                    val enc = encrypt(trimmed)
                        ?: throw IllegalStateException("Failed to encrypt Gemini API key")
                    putString(KEY_GEMINI_API_KEY_ENC, enc)
                }
            }
        }
    }

    fun resolveEffectiveGeminiKey(peer: FruLinkPeer): String {
        val override = peer.geminiApiKeyOverride.trim()
        return if (override.isNotEmpty()) override else getGeminiApiKey().trim()
    }

    fun getPeers(): List<FruLinkPeer> = synchronized(ioLock) {
        val raw = prefs.getString(KEY_PEERS_JSON, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            val list = ArrayList<FruLinkPeer>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").ifBlank { UUID.randomUUID().toString() }
                val type = runCatching {
                    FruLinkPeerType.valueOf(obj.optString("type", FruLinkPeerType.BRIDGE.name))
                }.getOrDefault(FruLinkPeerType.BRIDGE)
                val scheme = runCatching {
                    FruLinkWsScheme.valueOf(obj.optString("scheme", FruLinkWsScheme.WS.name))
                }.getOrDefault(FruLinkWsScheme.WS)
                list.add(
                    FruLinkPeer(
                        id = id,
                        name = obj.optString("name", "Muse"),
                        type = type,
                        host = decrypt(obj.optString("encHost", "")) ?: obj.optString("host", ""),
                        port = obj.optInt("port", FRULINK_DEFAULT_WS_PORT).coerceIn(1, 65535),
                        scheme = scheme,
                        authToken = decrypt(obj.optString("encToken", "")) ?: "",
                        geminiModel = obj.optString("geminiModel", DEFAULT_FRULINK_GEMINI_MODEL)
                            .ifBlank { DEFAULT_FRULINK_GEMINI_MODEL },
                        geminiSystemInstruction = decrypt(obj.optString("encSystemInstruction", ""))
                            ?: DEFAULT_FRULINK_GEMINI_SYSTEM_INSTRUCTION,
                        geminiApiKeyOverride = decrypt(obj.optString("encGeminiKeyOverride", "")) ?: "",
                        enabled = obj.optBoolean("enabled", true),
                        createdAt = obj.optLong("createdAt", System.currentTimeMillis())
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun savePeers(peers: List<FruLinkPeer>) {
        synchronized(ioLock) {
            val array = JSONArray().apply {
                peers.forEach { p ->
                    put(
                        JSONObject().apply {
                            put("id", p.id)
                            put("name", p.name)
                            put("type", p.type.name)
                            put("encHost", encrypt(p.host) ?: "")
                            put("port", p.port.coerceIn(1, 65535))
                            put("scheme", p.scheme.name)
                            put("encToken", encrypt(p.authToken) ?: "")
                            put("geminiModel", p.geminiModel.ifBlank { DEFAULT_FRULINK_GEMINI_MODEL })
                            put("encSystemInstruction", encrypt(p.geminiSystemInstruction) ?: "")
                            put("encGeminiKeyOverride", encrypt(p.geminiApiKeyOverride) ?: "")
                            put("enabled", p.enabled)
                            put("createdAt", p.createdAt)
                        }
                    )
                }
            }
            prefs.edit { putString(KEY_PEERS_JSON, array.toString()) }
        }
    }

    fun upsertPeer(peer: FruLinkPeer): List<FruLinkPeer> = synchronized(ioLock) {
        val current = getPeers().toMutableList()
        val idx = current.indexOfFirst { it.id == peer.id }
        if (idx >= 0) current[idx] = peer else current.add(peer)
        savePeers(current)
        current
    }

    fun deletePeer(peerId: String): List<FruLinkPeer> = synchronized(ioLock) {
        val next = getPeers().filterNot { it.id == peerId }
        savePeers(next)
        removeQueuedForPeer(peerId)
        deleteRoomHistory(FruLinkPeer.dmRoomIdForPeer(peerId))
        next
    }

    fun getUnreadCounts(): Map<String, Int> = synchronized(ioLock) {
        val raw = prefs.getString(KEY_UNREAD_JSON, null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val map = LinkedHashMap<String, Int>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optInt(k, 0)
                if (v > 0) map[k] = v
            }
            map
        }.getOrDefault(emptyMap())
    }

    fun setUnreadCounts(counts: Map<String, Int>) {
        synchronized(ioLock) {
            val obj = JSONObject()
            counts.forEach { (k, v) -> if (v > 0) obj.put(k, v) }
            prefs.edit { putString(KEY_UNREAD_JSON, obj.toString()) }
        }
    }

    fun loadAllRoomMessages(roomIds: Iterable<String>): Map<String, List<FruLinkMessage>> = synchronized(ioLock) {
        val out = LinkedHashMap<String, List<FruLinkMessage>>()
        roomIds.forEach { roomId ->
            out[roomId] = loadRoomMessages(roomId)
        }
        if (!out.containsKey(FRULINK_GROUP_ROOM_ID)) {
            out[FRULINK_GROUP_ROOM_ID] = loadRoomMessages(FRULINK_GROUP_ROOM_ID)
        }
        out
    }

    fun loadRoomMessages(roomId: String): List<FruLinkMessage> = synchronized(ioLock) {
        val file = roomHistoryFile(roomId)
        if (!file.exists()) return emptyList()
        val raw = runCatching { decrypt(file.readText(Charsets.UTF_8)) ?: file.readText(Charsets.UTF_8) }
            .getOrNull() ?: return emptyList()
        return parseMessageArray(raw)
    }

    fun saveRoomMessages(roomId: String, messages: List<FruLinkMessage>) {
        synchronized(ioLock) {
            val bounded = if (messages.size > MAX_HISTORY_PER_ROOM) {
                messages.takeLast(MAX_HISTORY_PER_ROOM)
            } else {
                messages
            }
            val payload = encodeMessageArray(bounded)
            val encrypted = encrypt(payload) ?: payload
            val file = roomHistoryFile(roomId)
            runCatching { file.writeText(encrypted, Charsets.UTF_8) }
        }
    }

    fun deleteRoomHistory(roomId: String) {
        synchronized(ioLock) {
            runCatching { roomHistoryFile(roomId).delete() }
        }
    }

    fun loadOutboundQueue(): List<FruLinkQueuedDispatch> = synchronized(ioLock) {
        val raw = prefs.getString(KEY_OUTBOUND_QUEUE_JSON, null) ?: return emptyList()
        val plain = decrypt(raw) ?: raw
        return runCatching {
            val arr = JSONArray(plain)
            val list = ArrayList<FruLinkQueuedDispatch>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val msgObj = obj.optJSONObject("message") ?: continue
                val msg = parseMessageObject(msgObj) ?: continue
                list.add(
                    FruLinkQueuedDispatch(
                        queueId = obj.optString("queueId", UUID.randomUUID().toString()),
                        targetPeerId = obj.optString("targetPeerId", ""),
                        roomId = obj.optString("roomId", msg.roomId),
                        message = msg,
                        queuedAtMs = obj.optLong("queuedAtMs", System.currentTimeMillis())
                    )
                )
            }
            list.filter { it.targetPeerId.isNotBlank() }
        }.getOrDefault(emptyList())
    }

    fun enqueueDispatch(item: FruLinkQueuedDispatch) {
        synchronized(ioLock) {
            val current = loadOutboundQueue().toMutableList()
            val exists = current.any {
                it.targetPeerId == item.targetPeerId && it.message.messageId == item.message.messageId
            }
            if (!exists) {
                current.add(item)
                saveOutboundQueue(
                    if (current.size > MAX_QUEUE_ENTRIES) current.takeLast(MAX_QUEUE_ENTRIES) else current
                )
            }
        }
    }

    fun removeQueuedItem(queueId: String) {
        synchronized(ioLock) {
            val next = loadOutboundQueue().filterNot { it.queueId == queueId }
            saveOutboundQueue(next)
        }
    }

    fun removeQueuedForPeer(peerId: String) {
        synchronized(ioLock) {
            val next = loadOutboundQueue().filterNot { it.targetPeerId == peerId }
            saveOutboundQueue(next)
        }
    }

    private fun saveOutboundQueue(items: List<FruLinkQueuedDispatch>) {
        val arr = JSONArray().apply {
            items.forEach { item ->
                put(
                    JSONObject().apply {
                        put("queueId", item.queueId)
                        put("targetPeerId", item.targetPeerId)
                        put("roomId", item.roomId)
                        put("queuedAtMs", item.queuedAtMs)
                        put("message", encodeMessageObject(item.message))
                    }
                )
            }
        }
        val payload = arr.toString()
        val enc = encrypt(payload) ?: payload
        prefs.edit { putString(KEY_OUTBOUND_QUEUE_JSON, enc) }
    }

    fun createSafeMediaFile(attachmentId: String, requestedFileName: String): File {
        val sanitizedBase = requestedFileName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "attachment.bin" }
            .take(80)
        val safeId = attachmentId.replace(Regex("[^A-Za-z0-9_-]"), "").take(24).ifBlank { "att" }
        val target = File(mediaDir, "${safeId}_$sanitizedBase").canonicalFile
        val rootCanonical = mediaDir.canonicalFile
        require(target.path.startsWith(rootCanonical.path + File.separator)) {
            "Path traversal rejected"
        }
        return target
    }

    fun isSafeMediaFile(file: File): Boolean {
        val rootCanonical = runCatching { mediaDir.canonicalFile }.getOrNull() ?: return false
        val targetCanonical = runCatching { file.canonicalFile }.getOrNull() ?: return false
        return targetCanonical.path.startsWith(rootCanonical.path + File.separator)
    }

    private fun roomHistoryFile(roomId: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(roomId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(32)
        return File(historyDir, "room_$digest.enc")
    }

    private fun encodeMessageArray(messages: List<FruLinkMessage>): String {
        val arr = JSONArray()
        messages.forEach { arr.put(encodeMessageObject(it)) }
        return arr.toString()
    }

    private fun encodeMessageObject(msg: FruLinkMessage): JSONObject = JSONObject().apply {
        put("messageId", msg.messageId)
        put("roomId", msg.roomId)
        put("roomType", msg.roomType.name)
        put("senderType", msg.senderType.name)
        put("senderId", msg.senderId)
        put("senderName", msg.senderName)
        put("text", msg.text)
        put("semantics", msg.semantics.wireValue)
        put("mentions", JSONArray(msg.mentions))
        put("replyChainDepth", msg.replyChainDepth)
        put("timestampMs", msg.timestampMs)
        put("deliveryState", msg.deliveryState.name)
        put("deliveredPeerIds", JSONArray(msg.deliveredPeerIds.toList()))
        put("errorNote", msg.errorNote)
        put("attachments", JSONArray().apply {
            msg.attachments.forEach { att ->
                put(
                    JSONObject().apply {
                        put("attachmentId", att.attachmentId)
                        put("fileName", att.fileName)
                        put("mimeType", att.mimeType)
                        put("sizeBytes", att.sizeBytes)
                        put("sha256", att.sha256)
                        put("localPath", att.localPath)
                    }
                )
            }
        })
    }

    private fun parseMessageArray(raw: String): List<FruLinkMessage> = runCatching {
        val arr = JSONArray(raw)
        val out = ArrayList<FruLinkMessage>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            parseMessageObject(obj)?.let(out::add)
        }
        out
    }.getOrDefault(emptyList())

    private fun parseMessageObject(obj: JSONObject): FruLinkMessage? = runCatching {
        val mentionsArr = obj.optJSONArray("mentions")
        val mentions = ArrayList<String>()
        if (mentionsArr != null) {
            for (i in 0 until mentionsArr.length()) {
                val m = mentionsArr.optString(i, "").trim()
                if (m.isNotEmpty()) mentions.add(m)
            }
        }
        val deliveredArr = obj.optJSONArray("deliveredPeerIds")
        val delivered = LinkedHashSet<String>()
        if (deliveredArr != null) {
            for (i in 0 until deliveredArr.length()) {
                val d = deliveredArr.optString(i, "").trim()
                if (d.isNotEmpty()) delivered.add(d)
            }
        }
        val attArr = obj.optJSONArray("attachments")
        val attachments = ArrayList<FruLinkAttachment>()
        if (attArr != null) {
            for (i in 0 until attArr.length()) {
                val a = attArr.optJSONObject(i) ?: continue
                attachments.add(
                    FruLinkAttachment(
                        attachmentId = a.optString("attachmentId", UUID.randomUUID().toString()),
                        fileName = a.optString("fileName", "file"),
                        mimeType = a.optString("mimeType", "application/octet-stream"),
                        sizeBytes = a.optLong("sizeBytes", 0L),
                        sha256 = a.optString("sha256", ""),
                        localPath = a.optString("localPath", "")
                    )
                )
            }
        }
        FruLinkMessage(
            messageId = obj.optString("messageId", UUID.randomUUID().toString()),
            roomId = obj.optString("roomId", FRULINK_GROUP_ROOM_ID),
            roomType = runCatching {
                FruLinkRoomType.valueOf(obj.optString("roomType", FruLinkRoomType.GROUP.name))
            }.getOrDefault(FruLinkRoomType.GROUP),
            senderType = runCatching {
                FruLinkSenderType.valueOf(obj.optString("senderType", FruLinkSenderType.SENSEI.name))
            }.getOrDefault(FruLinkSenderType.SENSEI),
            senderId = obj.optString("senderId", "sensei"),
            senderName = obj.optString("senderName", "Sensei"),
            text = obj.optString("text", ""),
            attachments = attachments,
            semantics = FruLinkMessageSemantic.fromWire(obj.optString("semantics", "ask")),
            mentions = mentions,
            replyChainDepth = obj.optInt("replyChainDepth", 0),
            timestampMs = obj.optLong("timestampMs", System.currentTimeMillis()),
            deliveryState = runCatching {
                FruLinkDeliveryState.valueOf(obj.optString("deliveryState", FruLinkDeliveryState.SENT.name))
            }.getOrDefault(FruLinkDeliveryState.SENT),
            deliveredPeerIds = delivered,
            errorNote = obj.optString("errorNote", "")
        )
    }.getOrNull()
}
