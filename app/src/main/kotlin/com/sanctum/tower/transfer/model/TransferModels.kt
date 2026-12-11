package com.sanctum.tower.transfer.model

import android.net.Uri
import org.json.JSONObject

object TransferProtocol {
    const val VERSION = "2.2"
    const val PROTOCOL_HTTPS = "https"
    const val DEFAULT_DEVICE_TYPE = "mobile"
    const val DEFAULT_PORT = 53317
    const val MULTICAST_IPV4_GROUP = "224.0.0.167"
    const val MULTICAST_IPV6_GROUP = "ff12::fd3a:e420"
    const val API_BASE = "/api/localsend/v2"
    const val PATH_REGISTER = "$API_BASE/register"
    const val PATH_PREPARE_UPLOAD = "$API_BASE/prepare-upload"
    const val PATH_UPLOAD = "$API_BASE/upload"
    const val PATH_CANCEL = "$API_BASE/cancel"
    const val PATH_INFO = "$API_BASE/info"
    const val SANCTUM_HEADER = "X-Sanctum-Tower"
    const val SANCTUM_HEADER_VALUE = "1"
}

data class RegisterDtoV2(
    val alias: String,
    val version: String = TransferProtocol.VERSION,
    val deviceModel: String? = null,
    val deviceType: String? = TransferProtocol.DEFAULT_DEVICE_TYPE,
    val fingerprint: String,
    val port: Int,
    val protocol: String = TransferProtocol.PROTOCOL_HTTPS,
    val download: Boolean = false,
    val announce: Boolean? = null,
    val sanctum: Boolean = false
) {
    fun toJson(includeAnnounce: Boolean = false): JSONObject = JSONObject().apply {
        put("alias", alias)
        put("version", version)
        if (!deviceModel.isNullOrBlank()) put("deviceModel", deviceModel)
        if (!deviceType.isNullOrBlank()) put("deviceType", deviceType)
        put("fingerprint", fingerprint)
        put("port", port)
        put("protocol", protocol)
        put("download", download)
        if (sanctum) put("sanctum", true)
        if (includeAnnounce && announce != null) {
            put("announce", announce)
        }
    }

    companion object {
        fun fromJson(obj: JSONObject): RegisterDtoV2? {
            val alias = obj.optStringOrNull("alias")?.takeIf { it.isNotBlank() } ?: return null
            val fingerprint = obj.optStringOrNull("fingerprint")?.takeIf { it.isNotBlank() } ?: return null
            val port = obj.optInt("port", -1)
            if (port !in 1..65535) return null
            return RegisterDtoV2(
                alias = alias,
                version = obj.optStringOrNull("version") ?: TransferProtocol.VERSION,
                deviceModel = obj.optStringOrNull("deviceModel"),
                deviceType = obj.optStringOrNull("deviceType"),
                fingerprint = fingerprint,
                port = port,
                protocol = obj.optStringOrNull("protocol")?.lowercase() ?: TransferProtocol.PROTOCOL_HTTPS,
                download = obj.optBoolean("download", false),
                announce = if (obj.has("announce") && !obj.isNull("announce")) obj.optBoolean("announce") else null,
                sanctum = obj.optBoolean("sanctum", false)
            )
        }
    }
}

data class RegisterResponseDtoV2(
    val alias: String,
    val version: String = TransferProtocol.VERSION,
    val deviceModel: String? = null,
    val deviceType: String? = TransferProtocol.DEFAULT_DEVICE_TYPE,
    val fingerprint: String,
    val download: Boolean = false,
    val sanctum: Boolean = true
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("alias", alias)
        put("version", version)
        if (!deviceModel.isNullOrBlank()) put("deviceModel", deviceModel)
        if (!deviceType.isNullOrBlank()) put("deviceType", deviceType)
        put("fingerprint", fingerprint)
        put("download", download)
        if (sanctum) put("sanctum", true)
    }
}

data class InfoResponseDtoV2(
    val alias: String,
    val version: String = TransferProtocol.VERSION,
    val deviceModel: String? = null,
    val deviceType: String? = TransferProtocol.DEFAULT_DEVICE_TYPE,
    val fingerprint: String,
    val download: Boolean = false,
    val sanctum: Boolean = true
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("alias", alias)
        put("version", version)
        if (!deviceModel.isNullOrBlank()) put("deviceModel", deviceModel)
        if (!deviceType.isNullOrBlank()) put("deviceType", deviceType)
        put("fingerprint", fingerprint)
        put("download", download)
        if (sanctum) put("sanctum", true)
    }
}

data class FileDto(
    val id: String,
    val fileName: String,
    val size: Long,
    val fileType: String,
    val sha256: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("fileName", fileName)
        put("size", size)
        put("fileType", fileType)
        if (!sha256.isNullOrBlank()) put("sha256", sha256)
    }

    companion object {
        fun fromJson(keyId: String, obj: JSONObject): FileDto? {
            val id = obj.optStringOrNull("id")?.takeIf { it.isNotBlank() } ?: keyId
            val fileName = obj.optStringOrNull("fileName")?.takeIf { it.isNotBlank() } ?: return null
            val size = obj.optLong("size", -1L)
            if (size < 0L) return null
            val fileType = obj.optStringOrNull("fileType") ?: "application/octet-stream"
            val sha256 = obj.optStringOrNull("sha256")?.takeIf { it.isNotBlank() }
            return FileDto(
                id = id,
                fileName = fileName,
                size = size,
                fileType = fileType,
                sha256 = sha256
            )
        }
    }
}

data class PrepareUploadRequestDto(
    val info: RegisterDtoV2,
    val files: Map<String, FileDto>
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("info", info.toJson(includeAnnounce = false))
        val filesJson = JSONObject()
        files.forEach { (id, dto) ->
            filesJson.put(id, dto.toJson())
        }
        put("files", filesJson)
    }

    companion object {
        fun fromJson(obj: JSONObject): PrepareUploadRequestDto? {
            val infoObj = obj.optJSONObject("info") ?: return null
            val info = RegisterDtoV2.fromJson(infoObj) ?: return null
            val filesObj = obj.optJSONObject("files") ?: return null
            val files = LinkedHashMap<String, FileDto>()
            val keys = filesObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val fileJson = filesObj.optJSONObject(key) ?: continue
                val fileDto = FileDto.fromJson(key, fileJson) ?: return null
                files[fileDto.id] = fileDto
            }
            if (files.isEmpty()) return null
            return PrepareUploadRequestDto(info = info, files = files)
        }
    }
}

data class PrepareUploadResponseDto(
    val sessionId: String,
    val files: Map<String, String>
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("sessionId", sessionId)
        val tokensJson = JSONObject()
        files.forEach { (id, token) ->
            tokensJson.put(id, token)
        }
        put("files", tokensJson)
    }

    companion object {
        fun fromJson(obj: JSONObject): PrepareUploadResponseDto? {
            val sessionId = obj.optStringOrNull("sessionId")?.takeIf { it.isNotBlank() } ?: return null
            val filesObj = obj.optJSONObject("files") ?: return null
            val tokens = LinkedHashMap<String, String>()
            val keys = filesObj.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val token = filesObj.optStringOrNull(id)?.takeIf { it.isNotBlank() } ?: continue
                tokens[id] = token
            }
            return PrepareUploadResponseDto(sessionId = sessionId, files = tokens)
        }
    }
}

data class DiscoveredDevice(
    val fingerprint: String,
    val alias: String,
    val deviceModel: String?,
    val deviceType: String?,
    val ip: String,
    val port: Int,
    val lastSeenMs: Long,
    val isSanctum: Boolean = false
) {
    val shortFingerprint: String
        get() = formatShortFingerprint(fingerprint)
}

enum class TransferDirection {
    OUTGOING,
    INCOMING
}

enum class FileTransferStatus {
    QUEUED,
    PREPARING,
    TRANSFERRING,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class PickedFileItem(
    val id: String,
    val uri: Uri,
    val fileName: String,
    val sizeBytes: Long,
    val mimeType: String
)

data class FileTransferProgress(
    val fileId: String,
    val fileName: String,
    val mimeType: String,
    val totalBytes: Long,
    val transferredBytes: Long,
    val status: FileTransferStatus,
    val errorMessage: String? = null
)

data class ActiveTransferSummary(
    val sessionId: String?,
    val direction: TransferDirection,
    val peerAlias: String,
    val peerFingerprint: String,
    val isConnecting: Boolean = false,
    val isActive: Boolean = false,
    val errorMessage: String? = null,
    val files: List<FileTransferProgress> = emptyList()
)

data class ReceivedTransferFile(
    val name: String,
    val path: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val mimeType: String,
    val isApk: Boolean
)

fun formatShortFingerprint(fingerprint: String): String {
    val clean = fingerprint.trim().uppercase()
    return if (clean.length <= 12) clean else "${clean.take(6)}:${clean.substring(clean.length - 6)}"
}

private fun JSONObject.optStringOrNull(key: String): String? {
    if (!has(key) || isNull(key)) return null
    return optString(key, "")
}
