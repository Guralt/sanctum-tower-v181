package com.sanctum.tower.frulink.network

import android.util.Base64
import com.sanctum.tower.frulink.model.DEFAULT_FRULINK_GEMINI_MODEL
import com.sanctum.tower.frulink.model.DEFAULT_FRULINK_GEMINI_SYSTEM_INSTRUCTION
import com.sanctum.tower.frulink.model.FruLinkAttachment
import com.sanctum.tower.frulink.model.FruLinkMessage
import com.sanctum.tower.frulink.model.FruLinkPeer
import com.sanctum.tower.frulink.model.FruLinkRoomType
import com.sanctum.tower.frulink.model.FruLinkSenderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class FruLinkGeminiClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()
) {
    companion object {
        private const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
        private const val MAX_HISTORY_TURNS = 24
        private const val MAX_INLINE_MEDIA_BYTES = 12L * 1024L * 1024L
        private const val MAX_INLINE_TEXT_BYTES = 256L * 1024L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }

    suspend fun generateReply(
        peer: FruLinkPeer,
        apiKey: String,
        roomType: FruLinkRoomType,
        history: List<FruLinkMessage>,
        allPeers: List<FruLinkPeer>
    ): Result<String> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("Gemini API key is not configured in Settings -> FruLink.")
            )
        }
        val model = peer.geminiModel.trim().ifBlank { DEFAULT_FRULINK_GEMINI_MODEL }
        val encodedModel = URLEncoder.encode(model, "UTF-8").replace("+", "%20")
        val url = "$BASE_URL/$encodedModel:generateContent"

        val systemText = buildSystemInstruction(peer, roomType, allPeers)
        val contents = buildContentsArray(peer, history)

        val requestJson = JSONObject().apply {
            put(
                "system_instruction",
                JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", systemText))
                    })
                }
            )
            put("contents", contents)
        }

        val request = Request.Builder()
            .url(url)
            .addHeader("x-goog-api-key", apiKey.trim())
            .post(requestJson.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        runCatching {
            httpClient.newCall(request).execute().use { response ->
                val bodyString = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val apiMsg = runCatching {
                        JSONObject(bodyString).optJSONObject("error")?.optString("message")
                    }.getOrNull().orEmpty()
                    val detail = apiMsg.ifBlank { "HTTP ${response.code}" }
                    throw IllegalStateException("Gemini error (${response.code}): $detail")
                }
                val root = JSONObject(bodyString)
                val candidates = root.optJSONArray("candidates")
                    ?: throw IllegalStateException("Gemini returned no candidates.")
                val firstCandidate = candidates.optJSONObject(0)
                    ?: throw IllegalStateException("Gemini returned an empty response.")
                val parts = firstCandidate.optJSONObject("content")?.optJSONArray("parts")
                val textBuilder = StringBuilder()
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val partText = parts.optJSONObject(i)?.optString("text", "").orEmpty()
                        if (partText.isNotEmpty()) {
                            if (textBuilder.isNotEmpty()) textBuilder.append('\n')
                            textBuilder.append(partText)
                        }
                    }
                }
                val finalOutput = textBuilder.toString().trim()
                if (finalOutput.isEmpty()) {
                    val finishReason = firstCandidate.optString("finishReason", "UNKNOWN")
                    throw IllegalStateException("Gemini produced empty output ($finishReason).")
                }
                finalOutput
            }
        }
    }

    private fun buildSystemInstruction(
        peer: FruLinkPeer,
        roomType: FruLinkRoomType,
        allPeers: List<FruLinkPeer>
    ): String {
        val base = peer.geminiSystemInstruction.trim()
            .ifBlank { DEFAULT_FRULINK_GEMINI_SYSTEM_INSTRUCTION }
        if (roomType != FruLinkRoomType.GROUP) {
            return "$base\n\nYour display name in this 1:1 FruLink chat is \"${peer.name}\"."
        }
        val roster = allPeers.filter { it.enabled }.joinToString(", ") { p ->
            "${p.name} (${p.type.name.lowercase()})"
        }
        return buildString {
            append(base)
            append("\n\nActive room: FruLink Group. Your name is \"")
            append(peer.name)
            append("\".")
            if (roster.isNotBlank()) {
                append(" Group participants: ")
                append(roster)
                append('.')
            }
            append(
                " Group Loop-Guard: Answer only what Sensei (or an explicit @${peer.name} mention) asks you. " +
                    "Do not output a \"[${peer.name}]:\" prefix on your reply."
            )
        }
    }

    private fun buildContentsArray(peer: FruLinkPeer, history: List<FruLinkMessage>): JSONArray {
        val recent = history.takeLast(MAX_HISTORY_TURNS)
        val contents = JSONArray()
        for (msg in recent) {
            val isSelf = msg.senderType == FruLinkSenderType.GEMINI && msg.senderId == peer.id
            val role = if (isSelf) "model" else "user"
            val parts = JSONArray()

            val headerTag = when {
                isSelf -> ""
                msg.senderType == FruLinkSenderType.SENSEI -> "[Sensei | ${msg.semantics.wireValue}] "
                else -> "[${msg.senderName} (${msg.senderType.name.lowercase()})] "
            }

            val bodyText = buildString {
                if (headerTag.isNotEmpty()) append(headerTag)
                append(msg.text.trim())
            }.trim()

            if (bodyText.isNotEmpty()) {
                parts.put(JSONObject().put("text", bodyText))
            }

            for (att in msg.attachments) {
                appendAttachmentParts(att, parts)
            }

            if (parts.length() == 0) {
                parts.put(JSONObject().put("text", "(empty message)"))
            }

            contents.put(
                JSONObject().apply {
                    put("role", role)
                    put("parts", parts)
                }
            )
        }
        return contents
    }

    private fun appendAttachmentParts(att: FruLinkAttachment, parts: JSONArray) {
        val file = if (att.localPath.isNotBlank()) File(att.localPath) else null
        if (file == null || !file.exists() || !file.isFile) {
            parts.put(JSONObject().put("text", "[Attachment: ${att.fileName} (${att.mimeType}, ${att.sizeBytes} bytes)]"))
            return
        }
        val mime = att.mimeType.lowercase()
        val isMediaOrPdf = mime.startsWith("image/") ||
            mime.startsWith("video/") ||
            mime.startsWith("audio/") ||
            mime == "application/pdf"

        if (isMediaOrPdf && file.length() in 1L..MAX_INLINE_MEDIA_BYTES) {
            val encoded = runCatching {
                Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
            }.getOrNull()
            if (!encoded.isNullOrEmpty()) {
                parts.put(
                    JSONObject().put(
                        "inline_data",
                        JSONObject().apply {
                            put("mime_type", att.mimeType.ifBlank { "application/octet-stream" })
                            put("data", encoded)
                        }
                    )
                )
                return
            }
        }

        val isTextLike = mime.startsWith("text/") ||
            mime == "application/json" ||
            mime == "application/xml" ||
            mime == "application/javascript" ||
            att.fileName.endsWith(".conf", ignoreCase = true) ||
            att.fileName.endsWith(".md", ignoreCase = true) ||
            att.fileName.endsWith(".kt", ignoreCase = true) ||
            att.fileName.endsWith(".py", ignoreCase = true) ||
            att.fileName.endsWith(".sh", ignoreCase = true) ||
            att.fileName.endsWith(".yaml", ignoreCase = true) ||
            att.fileName.endsWith(".yml", ignoreCase = true)

        if (isTextLike && file.length() in 1L..MAX_INLINE_TEXT_BYTES) {
            val textSnippet = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
            if (textSnippet != null) {
                parts.put(
                    JSONObject().put(
                        "text",
                        "[Attached text file: ${att.fileName}]\n```\n$textSnippet\n```"
                    )
                )
                return
            }
        }

        parts.put(JSONObject().put("text", "[Attachment: ${att.fileName} (${att.mimeType}, ${att.sizeBytes} bytes)]"))
    }
}
