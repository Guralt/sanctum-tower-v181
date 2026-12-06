package com.sanctum.tower.transfer.storage

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.sanctum.tower.transfer.model.PickedFileItem
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

interface IncomingFileSink : Closeable {
    val outputStream: OutputStream
    fun commit()
    fun abort()
}

class TransferMediaStore(private val context: Context) {

    fun resolvePickedFiles(uris: List<Uri>): List<PickedFileItem> {
        val resolver = context.contentResolver
        val result = ArrayList<PickedFileItem>(uris.size)
        val seen = HashSet<Uri>()
        for (uri in uris) {
            if (!seen.add(uri)) continue
            var displayName: String? = null
            var sizeBytes = -1L
            runCatching {
                resolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                            displayName = cursor.getString(nameIdx)
                        }
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            sizeBytes = cursor.getLong(sizeIdx)
                        }
                    }
                }
            }
            if (sizeBytes < 0L) {
                sizeBytes = runCatching {
                    resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
                }.getOrDefault(-1L)
            }
            if (sizeBytes < 0L) continue
            val cleanName = sanitizeFileName(
                displayName
                    ?: uri.lastPathSegment?.substringAfterLast('/')
                    ?: "file_${result.size + 1}"
            )
            val mimeType = resolver.getType(uri)?.takeIf { it.isNotBlank() }
                ?: guessMimeType(cleanName)
            result.add(
                PickedFileItem(
                    id = UUID.randomUUID().toString(),
                    uri = uri,
                    fileName = cleanName,
                    sizeBytes = sizeBytes,
                    mimeType = mimeType
                )
            )
        }
        return result
    }

    suspend fun computeSha256(uri: Uri): String? {
        val input = context.contentResolver.openInputStream(uri) ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        input.use { stream ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = stream.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return bytesToHex(digest.digest())
    }

    fun openIncomingTarget(fileName: String, mimeType: String): IncomingFileSink {
        val safeName = sanitizeFileName(fileName)
        val safeMime = mimeType.trim().takeIf { it.contains('/') } ?: guessMimeType(safeName)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, safeMime)
                put(
                    MediaStore.Downloads.RELATIVE_PATH,
                    "${Environment.DIRECTORY_DOWNLOADS}/$SUBFOLDER_NAME"
                )
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Failed to create MediaStore entry for $safeName")
            val stream = try {
                resolver.openOutputStream(uri, "w")
                    ?: throw IOException("Failed to open output stream for $safeName")
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
            return object : IncomingFileSink {
                override val outputStream: OutputStream = stream
                private var closed = false
                private var finalized = false

                override fun commit() {
                    if (finalized) return
                    finalized = true
                    runCatching { stream.flush() }
                    close()
                    val doneValues = ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                    resolver.update(uri, doneValues, null, null)
                }

                override fun abort() {
                    if (finalized) return
                    finalized = true
                    close()
                    runCatching { resolver.delete(uri, null, null) }
                }

                override fun close() {
                    if (!closed) {
                        closed = true
                        runCatching { stream.close() }
                    }
                }
            }
        }

        val targetDir = resolveLegacyDownloadDir()
        val destFile = allocateUniqueFile(targetDir, safeName)
        val stream = FileOutputStream(destFile)
        return object : IncomingFileSink {
            override val outputStream: OutputStream = stream
            private var closed = false
            private var finalized = false

            override fun commit() {
                if (finalized) return
                finalized = true
                runCatching { stream.flush() }
                close()
                runCatching {
                    MediaScannerConnection.scanFile(
                        context,
                        arrayOf(destFile.absolutePath),
                        arrayOf(safeMime),
                        null
                    )
                }
            }

            override fun abort() {
                if (finalized) return
                finalized = true
                close()
                runCatching { destFile.delete() }
            }

            override fun close() {
                if (!closed) {
                    closed = true
                    runCatching { stream.close() }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveLegacyDownloadDir(): File {
        val publicDownloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (publicDownloads != null) {
            val publicSubdir = File(publicDownloads, SUBFOLDER_NAME)
            if ((publicSubdir.exists() || publicSubdir.mkdirs()) && publicSubdir.canWrite()) {
                return publicSubdir
            }
        }
        val appDownloads = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(context.filesDir, "downloads")
        return File(appDownloads, SUBFOLDER_NAME).apply {
            if (!exists()) mkdirs()
        }
    }

    private fun allocateUniqueFile(dir: File, safeName: String): File {
        var candidate = File(dir, safeName)
        if (!candidate.exists()) return candidate
        val dotIdx = safeName.lastIndexOf('.')
        val base = if (dotIdx > 0) safeName.substring(0, dotIdx) else safeName
        val ext = if (dotIdx > 0) safeName.substring(dotIdx) else ""
        var counter = 1
        while (candidate.exists() && counter < 10_000) {
            candidate = File(dir, "$base ($counter)$ext")
            counter++
        }
        return candidate
    }

    companion object {
        const val SUBFOLDER_NAME = "Neural Transfer"

        fun sanitizeFileName(raw: String): String {
            val leaf = raw.replace('\\', '/').substringAfterLast('/')
            val cleaned = leaf
                .replace(Regex("[\\x00-\\x1F\\x7F<>:\"|?*]"), "_")
                .trim()
                .trimStart('.')
            return cleaned.ifEmpty { "unnamed_file" }
        }

        fun guessMimeType(fileName: String): String {
            val ext = fileName.substringAfterLast('.', "").lowercase()
            if (ext.isNotEmpty()) {
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
            }
            return "application/octet-stream"
        }

        private fun bytesToHex(bytes: ByteArray): String {
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                sb.append(HEX_CHARS[v ushr 4])
                sb.append(HEX_CHARS[v and 0x0F])
            }
            return sb.toString()
        }

        private val HEX_CHARS = "0123456789abcdef".toCharArray()
    }
}
